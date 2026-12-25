package cn.iocoder.yudao.module.kb.controller.admin.node;

import cn.iocoder.yudao.module.kb.node.KbNodeStore;
import cn.iocoder.yudao.module.kb.org.KbSubjectService;

import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbPermissionPreview;
import cn.iocoder.yudao.module.kb.node.KbPermissionPreview.Subject;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.space.KbSpaceService.GrantInput;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/node")
@RequiredArgsConstructor
public class KbNodeController {

    private final KbNodeService nodes;
    private final KbIdentityService identity;
    private final KbSubjectService subjects;
    private final KbPermissionPreview preview;

    private static final String GRANT_PERMISSION = """
            (#nodeId == null && @ss.hasPermission('kb:space:grant'))
            || (#nodeId != null && @ss.hasPermission('kb:node:grant'))
            """;

    public record AclView(KbNodeStore.AclMode mode, Long inheritsFrom, List<KbSubjectService.GrantView> grants) {
    }

    public record DefaultAclInput(@Positive long revision, boolean revokePublicLinks, boolean inherit,
                                  @Size(max = 500) List<@NotNull @Valid GrantInput> grants) {
    }

    @GetMapping("/tree")
    @PreAuthorize("@ss.hasPermission('kb:space:query')")
    public CommonResult<KbNodeService.TreeView> tree(@RequestParam long spaceId) {
        return success(nodes.tree(actor(), spaceId));
    }

    @GetMapping("/get")
    @PreAuthorize("@ss.hasPermission('kb:space:query')")
    public CommonResult<KbNodeService.NodeView> get(@RequestParam long id) {
        return success(nodes.get(actor(), id));
    }

    @PostMapping("/folder")
    @PreAuthorize("@ss.hasPermission('kb:node:update')")
    public CommonResult<Long> createFolder(@Valid @RequestBody KbNodeService.Create input) {
        return success(nodes.createFolder(actor(), input));
    }

    @PutMapping("/rename")
    @PreAuthorize("@ss.hasPermission('kb:node:update')")
    public CommonResult<Boolean> rename(@RequestParam long id, @Valid @RequestBody KbNodeService.Rename input) {
        nodes.rename(actor(), id, input);
        return success(true);
    }

    @PostMapping("/move-impact")
    @PreAuthorize("@ss.hasPermission('kb:node:update')")
    public CommonResult<KbPermissionPreview.Impact> moveImpact(@RequestParam long id,
                                                              @Valid @RequestBody KbNodeService.Move input) {
        return success(preview.moveImpact(actor(), id, input));
    }

    @PutMapping("/move")
    @PreAuthorize("@ss.hasPermission('kb:node:update')")
    public CommonResult<Boolean> move(@RequestParam long id, @Valid @RequestBody KbNodeService.Move input) {
        nodes.move(actor(), id, input);
        return success(true);
    }

    @PutMapping("/reorder")
    @PreAuthorize("@ss.hasPermission('kb:node:update')")
    public CommonResult<Boolean> reorder(@RequestParam long id, @Valid @RequestBody KbNodeService.Reorder input) {
        nodes.reorder(actor(), id, input);
        return success(true);
    }

    @GetMapping("/move-spaces")
    @PreAuthorize("@ss.hasPermission('kb:node:update')")
    public CommonResult<List<KbNodeService.MoveSpace>> moveSpaces(@RequestParam long id) {
        return success(nodes.moveSpaces(actor(), id));
    }

    @GetMapping("/recycle-impact")
    @PreAuthorize("@ss.hasPermission('kb:node:update')")
    public CommonResult<KbNodeService.RecycleImpact> recycleImpact(@RequestParam long id, @RequestParam long revision) {
        return success(nodes.recycleImpact(actor(), id, revision));
    }

    @DeleteMapping("/recycle")
    @PreAuthorize("@ss.hasPermission('kb:node:update')")
    public CommonResult<Boolean> recycle(@RequestParam long id, @RequestParam long revision,
                                         @RequestParam(required = false) Integer expectedCount) {
        nodes.recycle(actor(), id, revision, expectedCount);
        return success(true);
    }

    @GetMapping("/acl")
    @PreAuthorize("@ss.hasPermission('kb:node:grant')")
    public CommonResult<AclView> acl(@RequestParam long id) {
        var acl = nodes.acl(actor(), id);
        return success(new AclView(acl.mode(), acl.inheritsFrom(), subjects.describeGrants(acl.grants())));
    }

    @PutMapping("/acl")
    @PreAuthorize("@ss.hasPermission('kb:node:grant')")
    public CommonResult<Boolean> replaceAcl(@RequestParam long id, @Valid @RequestBody KbNodeService.UpdateAcl input) {
        nodes.updateAcl(actor(), id, input);
        return success(true);
    }

    public record Subjects(@NotNull @Size(max = 500) List<@NotNull @Valid Subject> rows) {
    }

    @PostMapping("/grant-limits")
    @PreAuthorize(GRANT_PERMISSION)
    public CommonResult<List<KbPermissionPreview.Limit>> limits(
            @RequestParam long spaceId, @RequestParam(required = false) Long nodeId,
            @Valid @RequestBody Subjects input) {
        return success(preview.limits(actor(), spaceId, nodeId, input.rows()));
    }

    @PostMapping("/permission-preview")
    @PreAuthorize(GRANT_PERMISSION)
    public CommonResult<KbPermissionPreview.Comparison> compare(
            @RequestParam long spaceId, @RequestParam(required = false) Long nodeId,
            @RequestParam long userId, @Valid @RequestBody KbPermissionPreview.Change input) {
        return success(preview.compare(actor(), spaceId, nodeId, userId, input));
    }

    @PostMapping("/permission-impact")
    @PreAuthorize(GRANT_PERMISSION)
    public CommonResult<KbPermissionPreview.Impact> impact(
            @RequestParam long spaceId, @RequestParam(required = false) Long nodeId,
            @Valid @RequestBody KbPermissionPreview.Change input) {
        return success(preview.impact(actor(), spaceId, nodeId, input));
    }

    @GetMapping("/default-settings")
    @PreAuthorize("@ss.hasPermission('kb:space:grant')")
    public CommonResult<AclView> defaultSettings(@RequestParam long spaceId) {
        var acl = nodes.defaultSettings(actor(), spaceId);
        return success(new AclView(acl.mode(), null, subjects.describeGrants(acl.grants())));
    }

    @GetMapping("/default-acl")
    @PreAuthorize("@ss.hasPermission('kb:space:grant')")
    public CommonResult<List<KbSubjectService.GrantView>> defaultAcl(@RequestParam long spaceId) {
        return success(subjects.describeGrants(nodes.defaultAcl(actor(), spaceId)));
    }

    @PutMapping("/default-acl")
    @PreAuthorize("@ss.hasPermission('kb:space:grant')")
    public CommonResult<Boolean> replaceDefaultAcl(@RequestParam long spaceId, @Valid @RequestBody DefaultAclInput input) {
        if (input.inherit()) {
            nodes.inheritDefaultAcl(actor(), spaceId, input.revision(), input.revokePublicLinks());
        } else {
            nodes.setDefaultAcl(actor(), spaceId, input.revision(), input.grants(), input.revokePublicLinks());
        }
        return success(true);
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
