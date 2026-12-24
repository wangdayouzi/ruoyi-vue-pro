package cn.iocoder.yudao.server;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.content.KbDocumentService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.DocumentType;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import cn.iocoder.yudao.module.pms.service.pm.project.PmsKbPort;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.*;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name="pms.pm.kb-transfer.enabled",matchIfMissing=true)
public class PmsKbAdapter implements PmsKbPort {
    private final KbIdentityService identity;
    private final KbStore store;
    private final KbSpaceService spaces;
    private final KbNodeService nodes;
    private final KbNodeStore records;
    private final KbDocumentService documents;

    @Override
    public List<Target> targets(long tenantId,long uid) {
        var actor=identity.resolve(uid);
        Long org=store.organizationForTenant(tenantId);
        List<Target> result=new ArrayList<>();
        for(var space:spaces.list(actor)) {
            if(!Objects.equals(org,space.orgId())) continue;
            var tree=nodes.tree(actor,space.id());
            if(tree.rootActions().contains(Action.UPLOAD)) result.add(new Target(space.id(),null,space.name()+" / 根目录"));
            Map<Long,KbNodeService.NodeView> visible=new HashMap<>();
            tree.nodes().forEach(n->visible.put(n.id(),n));
            for(var n:tree.nodes()) {
                if(n.type()!=KbNodeStore.NodeType.FOLDER || !n.actions().contains(Action.UPLOAD))continue;
                var path=new ArrayDeque<String>();
                for(var p=n;p!=null;p=p.parentId()==null?null:visible.get(p.parentId())) {
                    path.addFirst(p.title());
                    if(p.parentId()!=null && !visible.containsKey(p.parentId())) path.addFirst("…");
                }
                result.add(new Target(space.id(),n.id(),space.name()+" / "+String.join(" / ",path)));
            }
        }
        return result;
    }

    @Override
    @Transactional(propagation=Propagation.MANDATORY,rollbackFor=Exception.class)
    public long draft(long tenantId,long uid,Target target,String title,String filename,byte[] bytes,UUID request) throws IOException {
        var space=store.space(target.spaceId(),true);
        if(space==null || !Objects.equals(store.organizationForTenant(tenantId),space.orgId()) || !targets(tenantId,uid).contains(target))
            throw invalidParamException("目录或权限已变更，请重新选择");
        if(records.list(space.id()).stream().anyMatch(n->n.recycledAt()==null && Objects.equals(n.parentId(),target.parentId())
                && title.equalsIgnoreCase(n.title())))throw invalidParamException("目标目录已有同名文档，请更换标题");
        var actor=identity.resolve(uid);
        var staged=documents.stage(actor,space.id(),target.parentId(),filename,new ByteArrayInputStream(bytes));
        return documents.create(actor,new KbDocumentService.Create(space.id(),target.parentId(),title,request,
                DocumentType.FILE,null,staged.id(),false));
    }
}
