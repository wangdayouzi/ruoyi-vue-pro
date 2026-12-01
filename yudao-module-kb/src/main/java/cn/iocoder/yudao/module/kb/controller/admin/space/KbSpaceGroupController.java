package cn.iocoder.yudao.module.kb.controller.admin.space;

import cn.iocoder.yudao.module.kb.space.KbSpaceService;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/space-group")
@PreAuthorize("@ss.hasPermission('kb:space:query')")
@RequiredArgsConstructor
public class KbSpaceGroupController {

    private final JdbcTemplate jdbc;
    private final KbIdentityService identity;
    private final KbSpaceService spaces;
    private final TransactionTemplate transactions;

    public record Group(long id, String name, List<Long> spaceIds) {
    }

    public record Save(@NotBlank @Size(max = 64) String name,
                       @NotNull @Size(max = 200) Set<@NotNull @Positive Long> spaceIds) {
    }

    @GetMapping
    public CommonResult<List<Group>> list() {
        Principal actor = actor();
        Set<Long> readable = readable(actor);
        var memberships = jdbc.query("""
                SELECT g.id,i.space_id FROM kb_space_group g
                JOIN kb_space_group_item i ON i.group_id=g.id WHERE g.user_id=? ORDER BY i.space_id
                """, (row, index) -> new long[]{row.getLong(1), row.getLong(2)}, actor.userId()).stream()
                .filter(item -> readable.contains(item[1]))
                .collect(Collectors.groupingBy(item -> item[0], Collectors.mapping(item -> item[1], Collectors.toList())));
        return success(jdbc.query("SELECT id,name FROM kb_space_group WHERE user_id=? ORDER BY name,id",
                (row, index) -> new Group(row.getLong(1), row.getString(2),
                        memberships.getOrDefault(row.getLong(1), List.of())), actor.userId()));
    }

    @PutMapping
    public CommonResult<Long> save(@RequestParam(required = false) Long id, @Valid @RequestBody Save input) {
        Principal actor = actor();
        if (!readable(actor).containsAll(input.spaceIds())) throw exception(NOT_FOUND);
        try {
            return success(transactions.execute(status -> save(actor.userId(), id, input)));
        } catch (DuplicateKeyException duplicate) {
            throw invalidParamException("分组名称已存在");
        }
    }

    private long save(long userId, Long id, Save input) {
        long groupId;
        if (id == null) {
            groupId = jdbc.queryForObject("INSERT INTO kb_space_group(user_id,name) VALUES (?,?) RETURNING id",
                    Long.class, userId, input.name().trim());
        } else {
            int updated = jdbc.update("UPDATE kb_space_group SET name=? WHERE id=? AND user_id=?",
                    input.name().trim(), id, userId);
            if (updated == 0) throw exception(NOT_FOUND);
            groupId = id;
        }
        jdbc.update("DELETE FROM kb_space_group_item WHERE group_id=?", groupId);
        jdbc.batchUpdate("INSERT INTO kb_space_group_item(group_id,space_id) VALUES (?,?)",
                input.spaceIds().stream().map(space -> new Object[]{groupId, space}).toList());
        return groupId;
    }

    @DeleteMapping
    public CommonResult<Boolean> delete(@RequestParam long id) {
        if (jdbc.update("DELETE FROM kb_space_group WHERE id=? AND user_id=?", id, actor().userId()) == 0) {
            throw exception(NOT_FOUND);
        }
        return success(true);
    }

    private Set<Long> readable(Principal actor) {
        return spaces.list(actor).stream().filter(space -> space.actions().contains(Action.VIEW))
                .map(KbSpaceService.SpaceView::id).collect(Collectors.toUnmodifiableSet());
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
