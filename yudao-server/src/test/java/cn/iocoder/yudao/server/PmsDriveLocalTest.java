package cn.iocoder.yudao.server;

import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import java.lang.reflect.Proxy;
import java.util.function.Function;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.pms.controller.admin.pm.PmsFileController;
import cn.iocoder.yudao.module.pms.controller.admin.pm.PmsFileController.*;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.project.PmsProjectDO;
import cn.iocoder.yudao.module.pms.service.pm.project.*;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.content.*;
import cn.iocoder.yudao.module.kb.search.KbSearchSettings;
import cn.iocoder.yudao.module.kb.space.KbCoverImages;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import cn.iocoder.yudao.module.kb.node.*;
import cn.iocoder.yudao.module.kb.dal.postgresql.*;
import cn.iocoder.yudao.module.infra.api.number.NumberRuleApi;
import org.mybatis.spring.SqlSessionTemplate;
import cn.iocoder.yudao.module.kb.attribute.KbAttributeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import cn.iocoder.yudao.module.system.api.permission.PermissionApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisXMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.UnaryOperator;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@EnabledIfEnvironmentVariable(named="PMS_DRIVE_LOCAL",matches="true")
class PmsDriveLocalTest {
    private static <T> T stub(Class<T> type, Function<String,Object> fn) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},
                (obj,m,args)->fn.apply(m.getName())));
    }
    private void login(long id) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser().setId(id),null,List.of()));
    }
    @Test void drive(@TempDir Path root) throws Exception {
        var ds=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:5432/yudao",System.getenv("PMS_DB_USER"),System.getenv("PMS_DB_PASSWORD"));
        var db=new JdbcTemplate(ds);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        var configuration=new MybatisConfiguration(new Environment("kb",new SpringManagedTransactionFactory(),ds));
        configuration.addMapper(KbLabelMapper.class);
        configuration.addMapper(KbSpaceGroupMapper.class);
        configuration.addMapper(KbAuditMapper.class);
        for(var res:new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/kb/*.xml")) {
            try(var input=res.getInputStream()) {
                new MybatisXMLMapperBuilder(input,configuration,res.toString(),configuration.getSqlFragments()).parse();
            }
        }
        var mapper=new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(configuration));
        var store=new KbStore(mapper.getMapper(KbSpaceMapper.class));
        var users=stub(AdminUserApi.class,method -> switch(method) {
            case "getUser" -> new AdminUserRespDTO().setId(1L).setStatus(0);
            case "getUserTenantId" -> 1L;
            default -> null;
        });
        var identity=new KbIdentityService(store,users,stub(PermissionApi.class,m->false));
        var covers = new KbCoverImages(url -> Files.isRegularFile(root.resolve(url.substring(1))),
                UnaryOperator.identity());
        var spaces = new KbSpaceService(store, identity, covers, new KbSearchSettings());
        var records=new KbNodeStore(mapper.getMapper(KbNodeMapper.class));
        var nodes=new KbNodeService(records,store,spaces);
        var docs=new KbDocumentService(new KbDocumentStore(mapper.getMapper(KbDocumentMapper.class)),records,nodes,store,spaces,identity,
                new KbPrivateFiles(root.toString()),tx,new KbAttributeService(mapper.getMapper(KbAttributeMapper.class),new ObjectMapper(),nodes,spaces,store,identity),stub(NumberRuleApi.class,m->null));
        var beans=new DefaultListableBeanFactory();
        beans.registerSingleton("adapter",new PmsKbAdapter(identity,store,spaces,nodes,records,docs));
        var security=stub(SecurityFrameworkService.class,m->true);
        var project=new PmsProjectDO().setId(14L).setStatus(1).setProjectState("ACTIVE").setRestrictedTasks(false);
        var members=stub(PmsProjectMemberService.class,m->m.equals("validateProjectMember")?project:null);
        var api=new PmsFileController(db,members,e->{},security,beans.getBeanProvider(PmsKbPort.class));
        TenantContextHolder.setTenantId(1L);
        login(1L);
        try {
            tx.executeWithoutResult(status->{
                status.setRollbackOnly();
                try {
                    var file=new MockMultipartFile("file","example.txt","text/plain","hello team".getBytes());
                    var mvc=MockMvcBuilders.standaloneSetup(api).build();
                    String base="/pms/pm/drive/";
                    mvc.perform(multipart(base+"upload").file(new MockMultipartFile("file","mvc.txt","text/plain","multipart".getBytes()))
                            .param("projectId","14")).andExpect(status().isOk());
                    var listed=mvc.perform(get(base+"list").param("projectId","14").param("search","mvc.txt"))
                            .andExpect(status().isOk()).andReturn().getResponse();
                    assertEquals(1,new ObjectMapper().readTree(listed.getContentAsByteArray()).path("data").path("total").asInt());
                    api.folder(new Edit(14,0,"create","验收目录",null,null));
                    long dir=db.queryForObject("select max(id) from pms_drive_folder where project_id=14 and name='验收目录'",Long.class);
                    var saved=api.upload(14,null,dir,null,null,false,"",file).getData();
                    long id=(long)saved.get("id"), vid=(long)saved.get("version_id");
                    assertTrue((boolean)api.upload(14,null,dir,null,null,false,"",file).getData().get("conflict"));
                    var second=new MockMultipartFile("file","updated.txt","text/plain","independent version two".getBytes());
                    long v2=(long)api.upload(14,null,null,id,vid,false,"v2",second).getData().get("version_id");
                    assertThrows(Exception.class,()->api.upload(14,null,null,id,vid,false,"",file));
                    assertEquals(2,api.history(14,id).getData().size());
                    var offline=new PmsFileController(db,members,e->{},security,new DefaultListableBeanFactory().getBeanProvider(PmsKbPort.class));
                    assertEquals(false,offline.list(14,null,null,"all","","",null,null,1).getData().get("transfer"));
                    assertArrayEquals(file.getBytes(),offline.download(14,vid,false).getBody());
                    assertThrows(Exception.class,()->offline.targets(14));
                    var fake=new MockMultipartFile("file","example.docx","application/zip",file.getBytes());
                    assertThrows(Exception.class,()->api.upload(14,null,null,null,null,false,"",fake));
                    assertArrayEquals(file.getBytes(),api.download(14,vid,false).getBody());
                    assertTrue(api.zip(14,List.of(vid)).getBody().length>0);
                    assertEquals(1L,api.list(14,null,dir,"folder","example","",null,null,1).getData().get("total"));
                    api.folder(new Edit(14,dir,"trash",null,null,1));
                    assertThrows(Exception.class,()->api.download(14,vid,false));
                    api.folder(new Edit(14,dir,"restore","验收目录",null,null));
                    api.edit(new Edit(14,id,"rename","new.txt",null,null));
                    api.edit(new Edit(14,id,"move",null,null,null));
                    api.edit(new Edit(14,id,"trash",null,null,null));
                    api.edit(new Edit(14,id,"restore","new.txt",0L,null));
                    db.update("update pms_work_item set status=3, completed_at=timestamp '2026-12-01 12:00' where id=52 and tenant_id=1 and project_id=14");
                    var attachment=api.upload(14,52L,null,null,null,false,"",file).getData();
                    assertEquals(1,db.queryForObject("select count(*) from pms_work_item where id=52 and tenant_id=1 and status=3 and completed_at=timestamp '2026-12-01 12:00'",Integer.class));
                    long taskVid=(long)attachment.get("version_id");
                    assertFalse(((List<?>)api.list(14,null,null,"tasks","","",null,null,1).getData().get("tasks")).isEmpty());
                    assertThrows(Exception.class,()->api.folder(new Edit(14,dir,"move","验收目录",dir,null)));
                    api.grant(14,100,true);
                    login(100L);
                    assertTrue((boolean)api.list(14,null,null,"all","","",null,null,1).getData().get("transfer"));
                    login(1L);
                    api.grant(14,100,false);
                    project.setRestrictedTasks(true);
                    assertEquals(1L,api.list(14,52L,null,"all","example","",null,null,1).getData().get("total"));
                    login(100L);
                    assertThrows(Exception.class,()->api.targets(14));
                    assertEquals(0L,api.list(14,null,null,"all","example","",null,null,1).getData().get("total"));
                    assertTrue(api.history(14,(long)attachment.get("id")).getData().isEmpty());
                    assertThrows(Exception.class,()->api.download(14,taskVid,false));
                    assertThrows(Exception.class,()->api.zip(14,List.of(vid,taskVid)));
                    db.update("update pms_project_member set level=4 where project_id=14 and user_id=100 and tenant_id=1");
                    assertThrows(Exception.class,()->api.download(14,vid,false));
                    assertThrows(Exception.class,()->api.upload(14,null,null,null,null,false,"",file));
                    login(1L);
                    var destination=api.targets(14).getData().stream().filter(t->t.spaceId()==7).findFirst().orElseThrow();
                    var req=new Transfer(14,v2,7,destination.parentId(),destination.path(),"PMS验收-"+UUID.randomUUID(),UUID.randomUUID());
                    var doc=api.transfer(req).getData();
                    assertEquals(doc,api.transfer(req).getData());
                    assertThrows(Exception.class,()->api.transfer(new Transfer(14,v2,7,destination.parentId(),destination.path(),req.title(),UUID.randomUUID())));
                    assertThrows(Exception.class,()->api.transfer(new Transfer(14,v2,7,destination.parentId(),destination.path(),"changed",req.requestId())));
                    api.upload(14,null,null,id,v2,false,"v3",file);
                    var draft=docs.draft(identity.resolve(1),doc);
                    assertEquals(0,draft.versionNo());
                    assertEquals("updated.txt",draft.attachment().filename());
                    assertEquals(second.getSize(),draft.attachment().sizeBytes());
                    assertArrayEquals(second.getBytes(),api.download(14,v2,false).getBody());
                    db.update("update pms_project_member set deleted=1 where tenant_id=1 and project_id=14 and user_id=100 and deleted=0");
                    login(100L);
                    assertThrows(Exception.class,()->api.list(14,null,null,"all","","",null,null,1));
                    assertThrows(Exception.class,()->api.download(14,vid,false));
                    login(1L);
                    assertThrows(Exception.class,()->api.transfer(new Transfer(14,v2,7,null,"wrong","moved",UUID.randomUUID())));
                }catch(Exception e){throw new RuntimeException(e);}
            });
        }finally{TenantContextHolder.clear();SecurityContextHolder.clearContext();}
    }
}
