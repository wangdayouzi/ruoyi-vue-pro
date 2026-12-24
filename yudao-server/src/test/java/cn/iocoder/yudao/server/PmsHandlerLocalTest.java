package cn.iocoder.yudao.server;

import java.lang.reflect.Proxy;
import java.util.function.Function;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.project.PmsProjectDO;
import cn.iocoder.yudao.module.pms.service.pm.project.*;
import cn.iocoder.yudao.module.pms.controller.admin.pm.PmsOperationsController;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PMS_DRIVE_LOCAL",matches="true")
class PmsHandlerLocalTest {
    private static <T> T stub(Class<T> type, Function<String,Object> fn) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},
                (obj,m,args)->fn.apply(m.getName())));
    }
    private void login(long id) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser().setId(id),null,List.of()));
    }
    @Test void multipleHandlers() {
        var ds=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:5432/yudao",System.getenv("PMS_DB_USER"),System.getenv("PMS_DB_PASSWORD"));
        var db=new JdbcTemplate(ds);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        var members=stub(PmsProjectMemberService.class,m->m.equals("hasProjectManagerPermission")?Boolean.TRUE:null);
        var projects=stub(PmsProjectService.class,m->new PmsProjectDO().setId(14L).setStatus(1).setProjectState("ACTIVE"));
        var api=new PmsOperationsController(db,members,projects,null,event->{});
        TenantContextHolder.setTenantId(1L);
        login(1L);
        try {
            tx.executeWithoutResult(status->{
                status.setRollbackOnly();
                var before=api.readFlow(14).getData();
                var rows=new ArrayList<>(before);
                rows.add(new PmFlow(null,"qc_buy","测试采购","#123456",2,false,"qc_pay",null,null,true,100L));
                rows.add(new PmFlow(null,"qc_pay","测试财务","#123456",2,false,null,null,null,true,null));
                var edit=new PmsOperationsController.FlowEdit(before,rows);
                assertTrue(api.saveFlow(14,edit).getData());
                var saved=api.readFlow(14).getData();
                assertEquals(before.size()+2,saved.size());
                assertTrue(saved.stream().anyMatch(x->x.code().equals("qc_buy") && x.handlerUserId()==100L));
                assertTrue(saved.stream().anyMatch(x->x.code().equals("qc_pay") && "TASK".equals(x.mode())));
                assertThrows(RuntimeException.class,()->api.saveFlow(14,edit));
                assertTrue(api.saveFlow(14,new PmsOperationsController.FlowEdit(saved,saved)).getData());
            });
        } finally {
            TenantContextHolder.clear();
            SecurityContextHolder.clearContext();
        }
    }
}
