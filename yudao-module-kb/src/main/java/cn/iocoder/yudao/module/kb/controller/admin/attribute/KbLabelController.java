package cn.iocoder.yudao.module.kb.controller.admin.attribute;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.attribute.KbLabelService;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbLabelMapper.Label;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/label")
@PreAuthorize("@ss.hasPermission('kb:attribute:manage')")
@RequiredArgsConstructor
public class KbLabelController {

    private final KbLabelService labels;
    private final KbIdentityService identity;

    public record Save(@NotBlank @Size(max = 64) String name,
                       @Pattern(regexp = "#[0-9a-fA-F]{6}", message = "请输入有效的标签颜色") String color) {
    }

    @GetMapping
    public CommonResult<List<Label>> list(@RequestParam long spaceId) {
        return success(labels.list(actor(), spaceId));
    }

    @PutMapping
    public CommonResult<Boolean> save(@RequestParam long spaceId, @RequestParam(required = false) Long id,
                                      @Valid @RequestBody Save input) {
        labels.save(actor(), spaceId, id, input.name(), input.color());
        return success(true);
    }

    @DeleteMapping
    public CommonResult<Boolean> delete(@RequestParam long spaceId, @RequestParam long id) {
        labels.delete(actor(), spaceId, id);
        return success(true);
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
