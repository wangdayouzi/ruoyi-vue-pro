package cn.iocoder.yudao.module.pms.service.pm.project;

import org.junit.jupiter.api.Test;
import java.util.List;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import static org.junit.jupiter.api.Assertions.*;

class PmFieldsTest {
    private static final String S = """
        [{"id":"cert","scope":"task","name":"证书编号","type":"text","required":"done","selectedOnly":true},
        {"id":"result","scope":"task","name":"结果","type":"one","required":"optional",
        "options":[{"id":"a","name":"有效"},{"id":"b","name":"失效","disabled":true}]}]
        """;
    @Test void scopedCompletion() {
        assertDoesNotThrow(()->PmFields.values(S,"task",null,null,null,"done","独立任务"));
        assertDoesNotThrow(()->PmFields.values(S,"task","[\"cert\"]",null,null,"create","核对证书"));
        assertThrows(ServiceException.class,()->PmFields.values(S,"task","[\"cert\"]",null,null,"done","核对证书"));
        assertDoesNotThrow(()->PmFields.values(S,"task","[\"cert\"]",null,"{\"cert\":\"123\"}","done","核对证书"));
    }
    @Test void disabledOptionsAndType() {
        String old="{\"result\":\"b\"}";
        assertThrows(ServiceException.class,()->PmFields.values(S,"task",null,null,old,"create","核对证书"));
        assertDoesNotThrow(()->PmFields.values(S,"task",null,old,old,"edit","核对证书"));
        assertThrows(ServiceException.class,()->PmFields.schema(S.replace("text","integer"),S));
        assertThrows(ServiceException.class,()->PmFields.values(S,"task",null,null,"{\"hidden\":\"a\"}","edit","核对证书"));
    }
    @Test void checkReachability() {
        var pending=new PmFlow(null,"a","待处理",null,1,true,"b",null,null,false);
        var doing=new PmFlow(null,"b","进行中",null,2,false,"a",null,null,false);
        var done=new PmFlow(null,"c","完成",null,3,false,null,null,null,false);
        assertThrows(ServiceException.class,()->PmFlow.validate(List.of(pending,doing,done)));
        assertDoesNotThrow(()->PmFlow.validate(List.of(pending,new PmFlow(null,"b","进行中",null,2,false,"c",null,null,false),done)));
    }
    @Test void hiddenAndExport() {
        String raw="{\"cert\":\"A\",\"result\":\"a\"}";
        String schema=S.replace("\"done\"","\"optional\",\"managerOnly\":true").replace("\"one\"","\"one\",\"exportable\":true");
        assertEquals("[]", PmFields.visibleKeys(schema, "[\"cert\",\"unknown\"]"));
        assertFalse(PmFields.visibleValues(schema,raw).contains("cert"));
        assertFalse(PmFields.visibleSchema(schema).contains("证书编号"));
        assertThrows(ServiceException.class,()->PmFields.mergeInput(schema,raw,raw,false));
        assertTrue(PmFields.mergeInput(schema,raw,"{}",false).contains("cert"));
        assertEquals("结果：有效",PmFields.export(PmFields.schema(schema,null),raw));
    }

    @Test void excelPreview() {
        var fields=PmFields.fromExcel(S,"证书编号：C-1\\n结果：有效".replace("\\n","\n"),false);
        assertTrue(fields.keys().contains("cert"));
        assertTrue(fields.values().contains("C-1"));
        assertThrows(ServiceException.class,()->PmFields.fromExcel(S,"结果：失效",false));
        assertThrows(ServiceException.class,()->PmFields.fromExcel(S,"结果：无效",false));
    }

}
