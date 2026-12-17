package cn.iocoder.yudao.module.kb.controller.admin.space;

import cn.iocoder.yudao.module.kb.space.KbSpaceGroupService;
import cn.iocoder.yudao.module.kb.space.KbSpaceGroupService.Group;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/space-group")
@PreAuthorize("@ss.hasPermission('kb:space:query')")
@RequiredArgsConstructor
public class KbSpaceGroupController {

    private final KbIdentityService identity;
    private final KbSpaceGroupService groups;

    public record Save(@NotBlank @Size(max = 64) String name,
                       @NotNull @Size(max = 200) Set<@NotNull @Positive Long> spaceIds) {
    }

    @GetMapping
    public CommonResult<List<Group>> list() {
        return success(groups.list(actor()));
    }

    @PutMapping
    public CommonResult<Long> save(@RequestParam(required = false) Long id, @Valid @RequestBody Save input) {
        return success(groups.save(actor(), id, input.name(), input.spaceIds()));
    }

    @DeleteMapping
    public CommonResult<Boolean> delete(@RequestParam long id) {
        groups.delete(actor(), id);
        return success(true);
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
