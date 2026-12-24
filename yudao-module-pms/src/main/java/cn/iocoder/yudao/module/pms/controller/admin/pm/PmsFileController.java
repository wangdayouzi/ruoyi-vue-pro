package cn.iocoder.yudao.module.pms.controller.admin.pm;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.module.pms.service.pm.project.*;
import cn.iocoder.yudao.module.pms.service.pm.workitem.PmsWorkItemServiceImpl.Change;
import lombok.RequiredArgsConstructor;
import org.apache.tika.Tika;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.*;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/pms/pm/drive")
@RequiredArgsConstructor
@PreAuthorize("@ss.hasPermission('pms:pm:work-item:query')")
public class PmsFileController {
    private final JdbcTemplate db;
    private final PmsProjectMemberService members;
    private final ApplicationEventPublisher events;
    private final SecurityFrameworkService security;
    private final ObjectProvider<PmsKbPort> kb;
    private static final String WRITE="@ss.hasPermission('pms:pm:work-item:query') and @ss.hasPermission('pms:pm:work-item:update')";
    private static final int MAX=20*1024*1024;
    private record Scope(long tid,long pid,long uid,boolean manager,boolean writer,boolean restricted,boolean transfer) {
        Map<String,Object> args() {
            return new HashMap<>(Map.of("tid",tid,"pid",pid,"uid",uid,"restricted",restricted));
        }
    }

    private Scope scope(long pid,boolean edit) {
        long tid=TenantContextHolder.getRequiredTenantId(), uid=getLoginUserId();
        if(edit) members.lockActiveProject(pid);
        var project=members.validateProjectMember(pid,uid);
        var list=db.queryForList("""
            select m.level,m.can_transfer_file from pms_project_member m join system_users u
              on u.id=m.user_id and u.tenant_id=m.tenant_id and u.deleted=0 and u.status=0
            where m.project_id=? and m.tenant_id=? and m.user_id=? and m.deleted=0
            """,pid,tid,uid);
        if(list.size()!=1 || project.getStatus()==3) throw invalidParamException("项目不可访问");
        var row=list.get(0);
        int level=((Number)row.get("level")).intValue();
        boolean manager=level==1 || level==2, writer=manager || level==3;
        if(edit && !writer) throw invalidParamException("项目只读");
        return new Scope(tid,pid,uid,manager,writer,!manager && Boolean.TRUE.equals(project.getRestrictedTasks()),
                writer && (manager || Boolean.TRUE.equals(row.get("can_transfer_file"))));
    }
    private void audit(Scope s,Long item,String action,String details) {
        events.publishEvent(new Change(s.pid,item,s.uid,action,null,details));
    }
    private static final String RELATED="""
        (w.assignee_user_id=:uid or w.reviewer_id=:uid or w.creator=cast(:uid as text)
          or exists(select 1 from pms_work_item_member a where a.tenant_id=:tid and a.project_id=:pid
              and a.work_item_id=w.id and a.user_id=:uid and a.deleted=0))
        """;
    private static final String SOURCE="""
        from pms_drive_file f
        left join pms_work_item w on w.id=f.item_id and w.tenant_id=f.tenant_id and w.project_id=f.project_id and w.deleted=0
        left join pms_drive_folder d on d.id=f.folder_id and d.tenant_id=f.tenant_id and d.project_id=f.project_id
        """;
    private static final String PARENT=" left join pms_work_item parent on parent.id=w.parent_id and parent.project_id=f.project_id and parent.tenant_id=f.tenant_id "
            +"and parent.deleted=0 and parent.lifecycle_status in (1,2) and (not :restricted or coalesce("+RELATED.replace("w.","parent.")+",false)) ";
    private static final String SCOPE="""
        where f.tenant_id=:tid and f.project_id=:pid and (f.item_id is null or
            (w.lifecycle_status in (1,2) and (not :restricted or coalesce(
        """+RELATED+",false)))) ";
    private static final String META="""
        select f.id,f.item_id,f.folder_id,f.name,f.owner_id,f.batch,f.removed_at,d.name folder,concat_ws(' / ',parent.name,w.name) task,w.lifecycle_status,
        v.id version_id,v.version,v.created_at,v.name original,v.note,octet_length(v.payload) bytes,
        coalesce(u.nickname,'已离职') uploader
        """;
    private static final String USER_JOIN=" left join system_users u on u.tenant_id=f.tenant_id and u.id=v.uploader and u.deleted=0 ";
    private static final String LATEST=SOURCE+"""
        join lateral(select * from pms_project_file b where b.file_id=f.id and b.tenant_id=f.tenant_id
          and b.project_id=f.project_id and (b.removed_at is null or f.removed_at is not null)
          order by b.version desc limit 1) v on true
        """+USER_JOIN+PARENT+SCOPE;
    private static final String VERSIONS=SOURCE+"""
        join pms_project_file v on v.file_id=f.id and v.project_id=f.project_id and v.tenant_id=f.tenant_id
        """+USER_JOIN+PARENT+SCOPE+" and f.removed_at is null and v.removed_at is null ";
    private NamedParameterJdbcTemplate sql(){return new NamedParameterJdbcTemplate(db);}
    private Map<String,Object> one(String query,Map<String,Object> args) {
        var rows=sql().queryForList(query,args);
        if(rows.size()!=1) throw invalidParamException("文件不存在或无权访问");
        return rows.get(0);
    }
    private boolean task(Scope s,Long item,boolean write) {
        if(item==null)return true;
        var args=s.args(); args.put("item",item);
        var row=one("select w.lifecycle_status,coalesce("+RELATED+",false) related from pms_work_item w where w.tenant_id=:tid and w.project_id=:pid and w.id=:item and w.deleted=0 and w.lifecycle_status in (1,2)",args);
        if((write && !s.manager || s.restricted) && !Boolean.TRUE.equals(row.get("related")) || write && ((Number)row.get("lifecycle_status")).intValue()!=1)
            throw invalidParamException("该任务不允许此操作");
        return (s.manager || Boolean.TRUE.equals(row.get("related"))) && ((Number)row.get("lifecycle_status")).intValue()==1;
    }
    private Map<String,Object> file(Scope s,long id,boolean trash) {
        var args=s.args();args.put("id",id);
        var row=one(META+LATEST+" and f.id=:id and f.removed_at is "+(trash?"not null":"null"),args);
        if(!s.manager && (trash || !Objects.equals(row.get("owner_id"),s.uid))) throw invalidParamException("仅上传人或项目管理员可管理文件");
        task(s,(Long)row.get("item_id"),true);
        return row;
    }
    private Map<String,Object> version(Scope s,long id) {
        var args=s.args(); args.put("vid",id);
        return one(META+VERSIONS+" and v.id=:vid",args);
    }
    private byte[] content(Scope s,long vid) {
        if(!s.writer) throw invalidParamException("无原件下载权限");
        var args=s.args();args.put("vid",vid);
        return (byte[])one("select v.payload "+VERSIONS+" and v.id=:vid",args).get("payload");
    }

    @GetMapping("/list")
    @Transactional(readOnly=true)
    public CommonResult<Map<String,Object>> list(@RequestParam long projectId,@RequestParam(required=false) Long itemId,
            @RequestParam(required=false) Long folderId,@RequestParam(defaultValue="all") String view,
            @RequestParam(defaultValue="") String search,@RequestParam(defaultValue="") String uploader,
            @RequestParam(required=false) LocalDate start,@RequestParam(required=false) LocalDate end,
            @RequestParam(defaultValue="1") int page) {
        Scope s=scope(projectId,false);
        boolean trash="trash".equals(view);
        if(trash && !s.manager) throw invalidParamException("无回收站权限");
        boolean uploadAllowed=task(s,itemId,false);
        var args=s.args();
        String q=LATEST+(trash?" and f.removed_at is not null and f.batch is null":" and f.removed_at is null");
        if(itemId!=null){q+=" and f.item_id=:item";args.put("item",itemId);}
        else if("tasks".equals(view)) q+=" and f.item_id is not null";
        else if("folder".equals(view)){q+=" and f.item_id is null and coalesce(f.folder_id,0)=:dir";args.put("dir",folderId==null?0:folderId);}
        if(!search.isBlank()){q+=" and strpos(lower(f.name||' '||concat_ws(' ',parent.name,w.name)),lower(:text))>0";args.put("text",search.trim());}
        if(!uploader.isBlank()){q+=" and strpos(lower(u.nickname),lower(:person))>0";args.put("person",uploader.trim());}
        if(start!=null){q+=" and v.created_at>=:start";args.put("start",start);}
        if(end!=null){q+=" and v.created_at<:end";args.put("end",end.plusDays(1));}
        args.put("offset",Math.max(0L,page-1L)*30);
        var folders=db.queryForList("""
            select id,parent_id,name,removed_at from pms_drive_folder where tenant_id=? and project_id=?
              and (removed_at is null or (? and batch is not null and not exists
                (select 1 from pms_drive_folder p where p.id=pms_drive_folder.parent_id and p.batch=pms_drive_folder.batch)))
              order by name,id
            """,s.tid,s.pid,trash);
        var tasks="tasks".equals(view) ? sql().queryForList("""
            select distinct f.item_id as id,concat_ws(' / ',parent.name,w.name) as title
            """+LATEST+" and f.item_id is not null and f.removed_at is null order by title,id",args) : List.of();
        return success(Map.of("tasks",tasks,"uploadAllowed",uploadAllowed,"folders",folders,"total",sql().queryForObject("select count(*) "+q,args,Long.class),
                "rows",sql().queryForList(META+q+" order by v.created_at desc,v.id desc limit 30 offset :offset",args),
                "manager",s.manager,"writer",s.writer,"uid",s.uid,"transfer",s.transfer && security.hasPermission("kb:document:update") && kb.getIfAvailable()!=null));
    }

    @GetMapping("/history")
    public CommonResult<List<Map<String,Object>>> history(@RequestParam long projectId,@RequestParam long id) {
        var args=scope(projectId,false).args();args.put("id",id);
        return success(sql().queryForList(META+VERSIONS+" and f.id=:id order by v.version desc",args));
    }

    private String name(String value,int limit) {
        if(value==null || value.isBlank() || value.length()>limit || value.chars().anyMatch(Character::isISOControl)
                || value.matches(".*[\\\\/:*?\"<>|].*") || value.trim().endsWith("."))
            throw invalidParamException("名称为空、过长或包含非法字符");
        return value.trim();
    }
    private String ext(String filename) {
        int i=filename.lastIndexOf('.');
        return i<=0?"":filename.substring(i+1).toLowerCase(Locale.ROOT);
    }
    private boolean officePackage(byte[] bytes,String suffix) {
        String part=switch(suffix) {
            case "docx" -> "word/document.xml";
            case "xlsx" -> "xl/workbook.xml";
            default -> "ppt/presentation.xml";
        };
        boolean types=false, document=false;
        try(var archive=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            byte[] buffer=new byte[8192];
            long total=0;
            int entries=0;
            for(ZipEntry entry;(entry=archive.getNextEntry())!=null;) {
                if(++entries>10000) return false;
                String path=entry.getName();
                if(path.endsWith("vbaProject.bin")) return false;
                for(int n;(n=archive.read(buffer))!=-1;) {
                    total+=n;
                    if(total>256L*1024*1024) return false;
                }
                types|=path.equals("[Content_Types].xml");
                document|=path.equals(part);
            }
            return types && document;
        } catch(IOException | IllegalArgumentException malformed) {
            return false;
        }
    }
    private String detect(byte[] data,String filename) {
        String type=new Tika().detect(data);
        boolean valid=switch(ext(filename)) {
            case "pdf" -> type.equals("application/pdf");
            case "png","gif","webp","bmp" -> type.equals("image/"+ext(filename));
            case "jpg","jpeg" -> type.equals("image/jpeg");
            case "doc","xls","ppt" -> type.contains("ms") || type.contains("ole");
            case "docx","xlsx","pptx" -> officePackage(data,ext(filename));
            case "zip" -> type.contains("zip") || type.contains("openxml") || type.contains("ooxml");
            case "txt","csv","md" -> type.startsWith("text/") && !type.contains("html");
            case "mp4","mov" -> type.startsWith("video/");
            case "7z","rar" -> type.contains(ext(filename));
            default -> false;
        };
        if(!valid) throw invalidParamException("不支持该格式或内容与扩展名不匹配");
        return type;
    }
    private void directory(Scope s,Long id) {
        if(id==null)return;
        if(db.queryForObject("select count(*) from pms_drive_folder where tenant_id=? and project_id=? and id=? and removed_at is null",
                Integer.class,s.tid,s.pid,id)!=1) throw invalidParamException("目标目录不可用，请重新选择");
    }
    private Long duplicate(Scope s,Long dir,Long item,String filename,Long except) {
        return db.queryForObject("""
            select max(id) from pms_drive_file where tenant_id=? and project_id=? and folder_id is not distinct from ?
              and item_id is not distinct from ? and lower(name)=lower(?) and removed_at is null and id<>?
            """,Long.class,s.tid,s.pid,dir,item,filename,except==null?0L:except);
    }
    private long create(Scope s,Long item,Long dir,String filename) {
        return db.queryForObject("""
            insert into pms_drive_file(tenant_id,project_id,item_id,folder_id,name,owner_id) values(?,?,?,?,?,?) returning id
            """,Long.class,s.tid,s.pid,item,dir,filename,s.uid);
    }

    @PostMapping("/upload")
    @ApiAccessLog(requestEnable=false)
    @PreAuthorize(WRITE)
    @Transactional(rollbackFor=Exception.class)
    public CommonResult<Map<String,Object>> upload(@RequestParam long projectId,@RequestParam(required=false) Long itemId,
            @RequestParam(required=false) Long folderId,@RequestParam(required=false) Long id,
            @RequestParam(required=false) Long expected,@RequestParam(defaultValue="false") boolean keepBoth,
            @RequestParam(defaultValue="") String note,@RequestParam MultipartFile file) throws IOException {
        if(file.isEmpty() || file.getSize()>MAX || note.length()>500) throw invalidParamException("请选择非空且不超过20 MiB的文件，说明最多500字");
        String filename=name(file.getOriginalFilename(),255);
        Scope s=scope(projectId,true);
        byte[] bytes=file.getBytes();
        String mime=detect(bytes,filename);
        task(s,itemId,true);
        if(itemId!=null && folderId!=null)throw invalidParamException("任务附件不指定目录");
        directory(s,folderId);
        int number=1;
        if(id==null) {
            String title=filename;
            Long existing=duplicate(s,folderId,itemId,title,null);
            if(existing!=null && !keepBoth) {
                var args=s.args();args.put("id",existing);
                var current=one(META+LATEST+" and f.id=:id",args);
                return success(Map.of("conflict",true,"id",existing,"expected",current.get("version_id"),
                        "canReplace",s.manager || Objects.equals(current.get("owner_id"),s.uid)));
            }
            for(int i=2;existing!=null;i++) {
                int dot=filename.lastIndexOf('.');
                title=name(filename.substring(0,Math.min(dot,230))+" ("+i+")"+filename.substring(dot),255);
                existing=duplicate(s,folderId,itemId,title,null);
            }
            id=create(s,itemId,folderId,title);
        } else {
            var current=file(s,id,false);
            if(!Objects.equals(current.get("version_id"),expected)) throw invalidParamException("已有新版本，请刷新确认");
            if(!ext((String)current.get("name")).equals(ext(filename))) throw invalidParamException("请上传相同格式的新版本");
            itemId=(Long)current.get("item_id");
            number=db.queryForObject("select max(version)+1 from pms_project_file where file_id=? and tenant_id=? and project_id=?",Integer.class,id,s.tid,s.pid);
        }
        long vid=db.queryForObject("""
            insert into pms_project_file(tenant_id,project_id,item_id,folder,name,version,payload,uploader,file_id,note,mime)
            values(?,?,?,'项目资料',?,?,?,?,?,?,?) returning id
            """,Long.class,s.tid,s.pid,itemId,filename,number,bytes,s.uid,id,note,mime);
        audit(s,itemId,number==1?"upload":"fileVersion",filename+" V"+number+" #"+vid);
        return success(Map.of("id",id,"version_id",vid,"version",number));
    }

    public record Edit(long projectId,long id,String action,String name,Long folderId,Integer count) {}
    @PostMapping("/edit")
    @PreAuthorize(WRITE)
    @Transactional
    public CommonResult<Boolean> edit(@RequestBody Edit req) {
        Scope s=scope(req.projectId,true);
        boolean restore="restore".equals(req.action);
        var row=file(s,req.id,restore);
        if(row.get("batch")!=null)throw invalidParamException("请先恢复原目录");
        Long item=(Long)row.get("item_id");
        Long dir=(Long)row.get("folder_id");
        String title=(String)row.get("name");
        if("rename".equals(req.action) || restore && req.name!=null) {
            String next=name(req.name,255);
            if(!ext(next).equals(ext(title)))throw invalidParamException("不能修改扩展名");
            title=next;
        } else if("move".equals(req.action)) {
            if(item!=null)throw invalidParamException("任务附件不可移动");
            dir=req.folderId;
        } else if(!restore && !"trash".equals(req.action)) throw invalidParamException("无效操作");
        if(restore && item==null && req.folderId!=null)dir=req.folderId==0?null:req.folderId;
        directory(s,dir);
        if(duplicate(s,dir,item,title,req.id)!=null)throw invalidParamException("目标位置已有同名文件，请改名");
        db.update("""
            update pms_drive_file set name=?,folder_id=?,removed_at=case when ? then now() end
            where id=? and tenant_id=? and project_id=?
            """,title,dir,"trash".equals(req.action),req.id,s.tid,s.pid);
        audit(s,item,"file."+req.action,"#"+req.id+" "+row.get("name")+" → "+title+" 目录 "+dir);
        return success(true);
    }

    private List<Long> branch(Scope s,long id) {
        return db.queryForList("""
            with recursive tree(id) as (
              select id from pms_drive_folder where id=? and tenant_id=? and project_id=? and removed_at is null
              union select d.id from pms_drive_folder d join tree t on d.parent_id=t.id
                where d.tenant_id=? and d.project_id=? and d.removed_at is null
            ) select id from tree
            """,Long.class,id,s.tid,s.pid,s.tid,s.pid);
    }
    @PostMapping("/folder")
    @PreAuthorize(WRITE)
    @Transactional
    public CommonResult<Integer> folder(@RequestBody Edit req) {
        Scope s=scope(req.projectId,true);
        boolean make="create".equals(req.action),restore="restore".equals(req.action);
        if(!s.manager && !make) throw invalidParamException("请联系项目管理员整理目录");
        var args=s.args();args.put("id",req.id);
        var row=make?null:one("select * from pms_drive_folder where tenant_id=:tid and project_id=:pid and id=:id and removed_at is "+(restore?"not null":"null"),args);
        if("trash".equals(req.action)||"count".equals(req.action)) {
            var ids=branch(s,req.id);
            args.put("ids",ids);
            int count=ids.size()-1+sql().queryForObject("select count(*) from pms_drive_file where tenant_id=:tid and project_id=:pid and folder_id in (:ids) and removed_at is null",args,Integer.class);
            if("count".equals(req.action))return success(count);
            if(!Objects.equals(count,req.count))throw invalidParamException("目录内容已变更，请重新确认");
            args.put("batch",UUID.randomUUID());
            sql().update("update pms_drive_folder set batch=:batch,removed_at=now() where tenant_id=:tid and project_id=:pid and id in (:ids)",args);
            sql().update("update pms_drive_file set batch=:batch,removed_at=now() where tenant_id=:tid and project_id=:pid and folder_id in (:ids) and removed_at is null",args);
        } else {
            String title=name(req.name!=null?req.name:make?"":(String)row.get("name"),120);
            Long parent=req.folderId;
            if(!make && "rename".equals(req.action))parent=(Long)row.get("parent_id");
            directory(s,parent);
            if(!make && parent!=null && branch(s,req.id).contains(parent))throw invalidParamException("不能移入自身或下级目录");
            if(db.queryForObject("select count(*) from pms_drive_folder where tenant_id=? and project_id=? and parent_id is not distinct from ? and lower(name)=lower(?) and id<>? and removed_at is null",
                    Integer.class,s.tid,s.pid,parent,title,make?0L:req.id)>0)throw invalidParamException("同名文件夹已存在");
            if(make) db.update("insert into pms_drive_folder(tenant_id,project_id,parent_id,name,creator) values(?,?,?,?,?)",s.tid,s.pid,parent,title,s.uid);
            else {
                if(!Set.of("move","rename","restore").contains(req.action))throw invalidParamException("无效操作");
                if(restore) {
                    args.put("batch",row.get("batch"));
                    if(sql().queryForObject("select count(*) from pms_drive_folder where tenant_id=:tid and project_id=:pid and id=:id and parent_id in (select id from pms_drive_folder where batch=:batch)",args,Integer.class)>0)
                        throw invalidParamException("请恢复上级目录");
                }
                db.update("update pms_drive_folder set parent_id=?,name=?,removed_at=null,batch=null where id=? and tenant_id=? and project_id=?",parent,title,req.id,s.tid,s.pid);
                if(restore) for(String table:List.of("pms_drive_folder","pms_drive_file"))
                    sql().update("update "+table+" set removed_at=null,batch=null where tenant_id=:tid and project_id=:pid and batch=:batch",args);
            }
        }
        audit(s,null,"folder."+req.action,req.id+" "+(make?req.name:row.get("name"))+" → "+req.name+" 目录 "+req.folderId);
        return success(0);
    }

    private ResponseEntity<byte[]> response(byte[] bytes,String title) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("X-Content-Type-Options","nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
                        .filename(title,StandardCharsets.UTF_8).build().toString()).body(bytes);
    }
    @GetMapping("/download")
    @ApiAccessLog(responseEnable=false)
    public ResponseEntity<byte[]> download(@RequestParam long projectId,@RequestParam long versionId,
            @RequestParam(defaultValue="false") boolean preview) {
        Scope s=scope(projectId,false);
        var row=version(s,versionId);
        byte[] bytes=content(s,versionId);
        audit(s,(Long)row.get("item_id"),preview?"preview":"download",row.get("name")+" #"+versionId);
        return response(bytes,(String)row.get("name"));
    }
    @PostMapping("/zip")
    @ApiAccessLog(responseEnable=false)
    public ResponseEntity<byte[]> zip(@RequestParam long projectId,@RequestBody List<Long> versions) throws IOException {
        if(versions.isEmpty()||versions.size()>100)throw invalidParamException("一次可下载1至100份文件");
        Scope s=scope(projectId,false);
        long size=0;
        var buffer=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(buffer)) {
            for(long vid:new LinkedHashSet<>(versions)) {
                var row=version(s,vid);
                size+=((Number)row.get("bytes")).longValue();
                if(size>100L*1024*1024)throw invalidParamException("文件总大小超过100 MiB，请分批下载");
                String path=row.get("item_id")!=null?"任务-"+row.get("item_id"):"项目资料";
                if(row.get("folder_id")!=null) path+="/"+db.queryForObject("""
                    with recursive chain as (
                      select id,parent_id,name,0 depth from pms_drive_folder where id=? and tenant_id=? and project_id=?
                      union all select p.id,p.parent_id,p.name,c.depth+1 from pms_drive_folder p join chain c on c.parent_id=p.id
                        where p.tenant_id=? and p.project_id=?
                    ) select string_agg(case when name in ('.','..') then '_' else translate(name,'/'||chr(92),'__') end,'/' order by depth desc) from chain
                    """,String.class,row.get("folder_id"),s.tid,s.pid,s.tid,s.pid);
                zip.putNextEntry(new ZipEntry(path+"/"+vid+"-V"+row.get("version")+"-"+name((String)row.get("name"),255)));
                zip.write(content(s,vid));
                zip.closeEntry();
            }
        }
        scope(projectId,false);
        audit(s,null,"batchDownload",versions.toString());
        return response(buffer.toByteArray(),"项目文件.zip");
    }
    @GetMapping("/grants")
    public CommonResult<List<Map<String,Object>>> grants(@RequestParam long projectId) {
        Scope s=scope(projectId,false);
        if(!s.manager)throw invalidParamException("无管理权限");
        return success(db.queryForList("""
            select m.user_id,u.nickname,m.can_transfer_file from pms_project_member m join system_users u
             on m.user_id=u.id and u.tenant_id=m.tenant_id and u.deleted=0 and u.status=0
            where m.tenant_id=? and m.project_id=? and m.level=3 and m.deleted=0 order by m.user_id
            """,s.tid,s.pid));
    }
    @PostMapping("/grant")
    @PreAuthorize(WRITE)
    @Transactional
    public CommonResult<Boolean> grant(@RequestParam long projectId,@RequestParam long userId,@RequestParam boolean allowed) {
        Scope s=scope(projectId,true);
        if(!s.manager || db.update("update pms_project_member set can_transfer_file=? where tenant_id=? and project_id=? and user_id=? and level=3 and deleted=0",
                allowed,s.tid,s.pid,userId)!=1) throw invalidParamException("无权修改该成员");
        audit(s,null,"fileGrant",userId+" "+allowed);
        return success(true);
    }

    private PmsKbPort bridge(Scope s) {
        var port=kb.getIfAvailable();
        if(!s.transfer || !security.hasPermission("kb:document:update") || port==null)
            throw invalidParamException("未授权转存或知识库不可用");
        return port;
    }
    @GetMapping("/targets")
    @PreAuthorize(WRITE)
    public CommonResult<List<PmsKbPort.Target>> targets(@RequestParam long projectId) {
        Scope s=scope(projectId,false);
        return success(bridge(s).targets(s.tid,s.uid));
    }
    public record Transfer(long projectId,long versionId,long spaceId,Long parentId,String path,String title,UUID requestId) {}
    @PostMapping("/transfer")
    @PreAuthorize(WRITE)
    @Transactional(rollbackFor=Exception.class)
    public CommonResult<Long> transfer(@RequestBody Transfer req) throws IOException {
        Scope s=scope(req.projectId,true);
        var port=bridge(s);
        var row=version(s,req.versionId);
        String title=name(req.title,255);
        if(req.requestId==null)throw invalidParamException("缺少请求号");
        var existing=db.queryForList("select * from pms_drive_transfer where tenant_id=? and actor=? and request_id=?",s.tid,s.uid,req.requestId);
        if(!existing.isEmpty()) {
            var old=existing.get(0);
            if(!Objects.equals(old.get("project_id"),s.pid)||!Objects.equals(old.get("version_id"),req.versionId)
                    ||!Objects.equals(old.get("space_id"),req.spaceId)||!Objects.equals(old.get("parent_id"),req.parentId)
                    ||!Objects.equals(old.get("title"),title))throw invalidParamException("转存参数已变更");
            return success((Long)old.get("document_id"));
        }
        long doc=port.draft(s.tid,s.uid,new PmsKbPort.Target(req.spaceId,req.parentId,req.path),title,
                (String)row.get("original"),content(s,req.versionId),UUID.randomUUID());
        db.update("""
            insert into pms_drive_transfer(tenant_id,actor,request_id,project_id,version_id,space_id,parent_id,title,document_id)
            values(?,?,?,?,?,?,?,?,?)
            """,s.tid,s.uid,req.requestId,s.pid,req.versionId,req.spaceId,req.parentId,title,doc);
        audit(s,(Long)row.get("item_id"),"fileTransfer","版本 #"+req.versionId+" 已转存为独立草稿");
        return success(doc);
    }
}
