package cn.iocoder.yudao.module.kb.controller.admin.space;

import cn.iocoder.yudao.module.kb.org.KbSubjectService;

import cn.iocoder.yudao.module.kb.space.*;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/space")
@RequiredArgsConstructor
public class KbSpaceController {

    private final KbSpaceService spaces;
    private final KbIdentityService identity;
    private final KbNodeService nodes;
    private final KbSubjectService subjects;
    private final KbDocumentStore documents;
    private final KbStore store;

    public record Statistics(long id, long documents, long folders, long files, int administrators) {
    }

    @GetMapping("/list")
    @PreAuthorize("@ss.hasPermission('kb:space:query')")
    public CommonResult<List<KbSpaceService.SpaceView>> list() {
        return success(spaces.list(actor()));
    }

    @GetMapping("/statistics")
    @PreAuthorize("@ss.hasPermission('kb:space:query')")
    public CommonResult<List<Statistics>> statistics(@RequestParam List<Long> ids) {
        if (ids.size() > 20 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw invalidParamException("每次最多查询 20 个知识库");
        }
        Principal actor = actor();
        Set<Long> readable = spaces.readableSpaceIds(actor);
        return success(ids.stream().distinct().filter(readable::contains).map(id -> {
            var tree = nodes.tree(actor, id).nodes();
            Set<Long> fileIds = new HashSet<>(documents.fileDocumentIds(id));
            var visibleDocuments = tree.stream().filter(node -> node.type() == NodeType.DOCUMENT).toList();
            long files = visibleDocuments.stream().filter(node -> fileIds.contains(node.id())).count();
            return new Statistics(id, visibleDocuments.size(), tree.size() - visibleDocuments.size(),
                    files, store.admins(id).size());
        }).toList());
    }

    @GetMapping("/get")
    @PreAuthorize("@ss.hasPermission('kb:space:query')")
    public CommonResult<KbSpaceService.SpaceView> get(@RequestParam long id) {
        return success(spaces.get(actor(), id));
    }

    @GetMapping("/creation-organizations")
    @PreAuthorize("@ss.hasPermission('kb:space:create')")
    public CommonResult<List<KbStore.Organization>> creationOrganizations() {
        return success(spaces.creationOrganizations(actor()));
    }

    @PostMapping("/create")
    @PreAuthorize("@ss.hasPermission('kb:space:create')")
    public CommonResult<Long> create(@Valid @RequestBody KbSpaceService.Create input) {
        return success(spaces.create(actor(), input));
    }

    @PostMapping("/recycle")
    @PreAuthorize("@ss.hasPermission('kb:space:admin')")
    public CommonResult<Boolean> deleteSpace(@RequestParam long id, @Valid @RequestBody KbSpaceService.DeleteSpace input) {
        spaces.deleteSpace(actor(), id, input);
        return success(true);
    }

    @GetMapping("/recycled")
    @PreAuthorize("@ss.hasPermission('kb:space:admin')")
    public CommonResult<List<KbStore.DeletedSpace>> deletedSpaces() {
        return success(spaces.deletedSpaces(actor()));
    }

    @PutMapping("/restore")
    @PreAuthorize("@ss.hasPermission('kb:space:admin')")
    public CommonResult<Boolean> restoreSpace(@RequestParam long id, @RequestParam long revision) {
        spaces.restoreSpace(actor(), id, revision);
        return success(true);
    }

    @PutMapping("/update")
    @PreAuthorize("@ss.hasPermission('kb:space:update')")
    public CommonResult<Boolean> update(@RequestParam long id, @Valid @RequestBody KbSpaceService.Update input) {
        spaces.update(actor(), id, input);
        return success(true);
    }

    @GetMapping("/grants")
    @PreAuthorize("@ss.hasPermission('kb:space:grant')")
    public CommonResult<List<KbSubjectService.GrantView>> grants(@RequestParam long id) {
        return success(subjects.describeGrants(spaces.grants(actor(), id)));
    }

    @GetMapping("/public-share-count")
    @PreAuthorize("@ss.hasAnyPermissions('kb:space:update','kb:space:grant')")
    public CommonResult<Integer> activePublicShares(@RequestParam long id) {
        return success(spaces.activePublicShares(actor(), id));
    }

    @PutMapping("/grants")
    @PreAuthorize("@ss.hasPermission('kb:space:grant')")
    public CommonResult<Boolean> replaceGrants(@RequestParam long id, @Valid @RequestBody KbSpaceService.UpdateGrants input) {
        spaces.replaceGrants(actor(), id, input);
        return success(true);
    }

    @GetMapping("/administrators")
    @PreAuthorize("@ss.hasPermission('kb:space:admin')")
    public CommonResult<List<Long>> administrators(@RequestParam long id) {
        return success(spaces.administrators(actor(), id));
    }

    public record AdministratorOption(long id, String name) {
    }

    @GetMapping("/administrator-options")
    @PreAuthorize("@ss.hasPermission('kb:space:admin')")
    public CommonResult<List<AdministratorOption>> administratorOptions(@RequestParam long id) {
        var admins = spaces.administrators(actor(), id);
        var names = identity.displayNames(admins);
        return success(admins.stream().map(userId -> new AdministratorOption(userId, names.get(userId))).toList());
    }

    @PutMapping("/administrators")
    @PreAuthorize("@ss.hasPermission('kb:space:admin')")
    public CommonResult<Boolean> replaceAdministrators(@RequestParam long id,
                                                       @Valid @RequestBody KbSpaceService.UpdateAdmins input) {
        spaces.replaceAdministrators(actor(), id, input);
        return success(true);
    }

    @PutMapping("/recover-administrators")
    @PreAuthorize("@ss.hasPermission('kb:org:manage')")
    public CommonResult<Boolean> recoverAdministrators(@RequestParam long id,
                                                       @Valid @RequestBody KbSpaceService.UpdateAdmins input) {
        spaces.recoverAdministrators(actor(), id, input);
        return success(true);
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
