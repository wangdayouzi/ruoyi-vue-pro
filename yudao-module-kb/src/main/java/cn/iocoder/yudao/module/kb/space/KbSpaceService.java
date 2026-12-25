package cn.iocoder.yudao.module.kb.space;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Grant;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.SubjectType;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Visibility;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.framework.KbStore.Space;
import cn.iocoder.yudao.module.kb.search.KbSearchSettings;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbSpaceService {

    private static final ErrorCode CONFLICT = new ErrorCode(409, "知识库配置已变化，请刷新后重试");

    private final KbStore store;
    private final KbIdentityService identity;
    private final KbCoverImages covers;
    private final KbSearchSettings searchSettings;

    public record SpaceView(long id, long orgId, String name, String description, Visibility visibility,
                            long revision, Set<Action> actions, boolean canManage, String cover, String coverImage,
                            boolean watermarkEnabled, boolean fullTextEnabled, Instant createdAt) {
        public SpaceView forReader(Principal reader, Set<Long> admins, List<Grant> rules, Instant now) {
            boolean admin = admins.contains(reader.userId());
            long cap = KbAuthorization.limit(reader, admin, orgId, visibility, rules, now);
            return new SpaceView(id, orgId, name, description, visibility, revision, Action.fromMask(cap),
                    admin || reader.platformAdmin(), cover, coverImage, watermarkEnabled, fullTextEnabled, createdAt);
        }
    }

    public record GrantInput(@NotNull SubjectType subjectType, @Positive long subjectId,
                             boolean includeDescendants, @NotEmpty Set<@NotNull Action> actions, Instant expiresAt) {
    }

    public record Create(@Positive Long orgId, @NotBlank @Size(max = 120) String name,
                         @Size(max = 500) String description, @NotNull Visibility visibility,
                         @NotNull UUID requestId, @NotEmpty @Size(max = 100) List<@NotNull @Positive Long> admins,
                         @NotNull @Size(max = 500) List<@NotNull @Valid GrantInput> grants,
                         @Pattern(regexp = KbStore.COVER_PATTERN) String cover,
                         @Size(max = 1024) String coverImage, Boolean watermarkEnabled) {
        public Create(long orgId, String name, String description, Visibility visibility,
                      UUID requestId, List<Long> admins, List<GrantInput> grants) {
            this(orgId, name, description, visibility, requestId, admins, grants, null, null, null);
        }
    }

    public record Update(@Positive long revision, @NotBlank @Size(max = 120) String name,
                         @Size(max = 500) String description, @NotNull Visibility visibility,
                         boolean revokePublicLinks, @Pattern(regexp = KbStore.COVER_PATTERN) String cover,
                         @Size(max = 1024) String coverImage, Boolean watermarkEnabled) {
        public Update(long revision, String name, String description, Visibility visibility) {
            this(revision, name, description, visibility, false, null, null, null);
        }
    }

    public record UpdateGrants(@Positive long revision,
                               @NotNull @Size(max = 500) List<@NotNull @Valid GrantInput> grants,
                               boolean revokePublicLinks) {
        public UpdateGrants(long revision, List<GrantInput> grants) {
            this(revision, grants, false);
        }
    }

    public record UpdateAdmins(@Positive long revision, @NotEmpty @Size(max = 100) List<@NotNull @Positive Long> admins) {
    }

    public record DeleteSpace(@Positive long revision, @NotBlank @Size(max = 120) String name) {
    }

    public List<KbStore.DeletedSpace> deletedSpaces(Principal actor) {
        if (actor.platformAdmin()) return store.deletedSpaces();
        return store.deletedSpaces(actor.userId());
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteSpace(Principal actor, long id, DeleteSpace input) {
        Space space = requireAdministrator(actor, id, input.revision());
        if (!space.name().equals(input.name())) throw invalidParamException("请输入完整的知识库名称");
        store.markSpaceDeleted(id, actor.userId());
        audit(actor, id, "SPACE_RECYCLED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void restoreSpace(Principal actor, long id, long revision) {
        var space = store.lockDeletedSpace(id);
        if (space == null || !canManageSpace(actor, store.admins(id).contains(actor.userId()))) {
            throw exception(NOT_FOUND);
        }
        if (space.revision() != revision) throw exception(CONFLICT);
        store.markSpaceDeleted(id, null);
        audit(actor, id, "SPACE_RESTORED");
    }

    public List<SpaceView> list(Principal actor) {
        return list(actor, true);
    }

    private List<SpaceView> list(Principal actor, boolean includeCover) {
        Set<Long> managed = new HashSet<>(store.administeredSpaces(actor.userId()));
        Map<Long, List<Grant>> grants = store.grants().stream().collect(Collectors.groupingBy(KbStore.SpaceGrant::spaceId,
                Collectors.mapping(KbStore.SpaceGrant::grant, Collectors.toList())));
        Instant now = Instant.now();
        return store.spaces().stream().map(space -> view(actor, space, managed.contains(space.id()),
                        grants.getOrDefault(space.id(), List.of()), now, includeCover))
                .filter(candidate -> candidate != null).toList();
    }

    /** 检索不生成封面签名。指定知识库时只加载该库的授权。 */
    public List<SpaceView> searchSpaces(Principal actor, Long selectedSpace) {
        if (selectedSpace == null) return list(actor, false);
        Space space = store.space(selectedSpace, false);
        if (space == null) return List.of();
        SpaceView result = view(actor, space, store.admins(selectedSpace).contains(actor.userId()),
                store.grants(selectedSpace), Instant.now(), false);
        return result == null ? List.of() : List.of(result);
    }

    public Set<Long> readableSpaceIds(Principal actor) {
        return list(actor).stream().map(SpaceView::id).collect(Collectors.toSet());
    }

    public SpaceView get(Principal actor, long id) {
        Space space = store.space(id, false);
        SpaceView result = space == null ? null : view(actor, space, store.admins(id).contains(actor.userId()),
                store.grants(id), Instant.now(), true);
        if (result == null) {
            throw exception(NOT_FOUND);
        }
        return result;
    }

    private SpaceView view(Principal actor, Space space, boolean admin, List<Grant> grants, Instant now, boolean includeCover) {
        long actions = KbAuthorization.limit(actor, admin, space.orgId(), space.visibility(), grants, now);
        boolean manager = canManageSpace(actor, admin);
        if (actions == 0 && !manager) {
            return null;
        }
        return new SpaceView(space.id(), space.orgId(), space.name(), space.description(),
                space.visibility(), space.revision(), Action.fromMask(actions),
                manager, space.cover(), includeCover ? covers.displayUrl(space.coverImage()) : null,
                space.watermarkEnabled(), searchSettings.isFullTextEnabled(), space.createdAt());
    }

    /** Only enabled organizations can receive new spaces. */
    public List<KbStore.Organization> creationOrganizations(Principal actor) {
        return store.organizations().stream()
                .filter(org -> actor.platformAdmin() || org.virtualOrg() || actor.organizations().contains(org.id())).toList();
    }

    KbStore.Organization creationOrganization(Principal actor, Long orgId) {
        return creationOrganizations(actor).stream()
                .filter(org -> orgId == null ? org.virtualOrg()
                        : org.id() == orgId && (actor.platformAdmin() || actor.organizations().contains(orgId)))
                .findFirst().orElseThrow(() -> exception(FORBIDDEN));
    }

    @Transactional(rollbackFor = Exception.class)
    public long create(Principal actor, Create input) {
        KbStore.Organization organization = creationOrganization(actor, input.orgId());
        store.lockOrganization(organization.id());
        Space previous = store.existingRequest(actor.userId(), input.requestId());
        if (previous != null) {
            return retryCreation(previous, organization.id());
        }
        List<Long> admins = validatedAdmins(organization, input.admins());
        List<Grant> grants = validatedGrants(input.visibility(), input.grants());
        if (input.orgId() == null) validateAdminCandidates(admins, Set.of(), organization.id(), input.visibility(), grants);
        Long id = store.createSpace(actor.userId(), organization.id(), input.name().trim(), description(input.description()),
                input.visibility(), input.requestId(), input.cover() == null ? "BLUE" : input.cover(),
                covers.resolve(input.coverImage(), null), Boolean.TRUE.equals(input.watermarkEnabled()));
        if (id == null) {
            return retryCreation(store.existingRequest(actor.userId(), input.requestId()), organization.id());
        }
        store.replaceAdmins(id, admins);
        store.replaceGrants(id, grants);
        audit(actor, id, "SPACE_CREATED");
        return id;
    }

    private long retryCreation(Space previous, long orgId) {
        if (previous == null || previous.orgId() != orgId) {
            throw exception(CONFLICT);
        }
        return previous.id();
    }

    @Transactional(rollbackFor = Exception.class)
    public void update(Principal actor, long id, Update input) {
        Space space = requireAdministrator(actor, id, input.revision());
        if (input.visibility() == Visibility.GRANTED && space.visibility() != Visibility.GRANTED
                && store.grants(id).stream()
                .noneMatch(grant -> (grant.actions() & Action.DISCOVER.bit()) != 0
                        && (grant.expiresAt() == null || grant.expiresAt().isAfter(Instant.now())))) {
            throw invalidParamException("指定共享至少需要一项有效的发现授权");
        }
        store.updateSpace(space.id(), input.name().trim(), description(input.description()), input.visibility(),
                input.cover() == null ? space.cover() : input.cover(), covers.resolve(input.coverImage(), space.coverImage()),
                input.watermarkEnabled() == null ? space.watermarkEnabled() : input.watermarkEnabled());
        if (input.revokePublicLinks()) revokePublicLinks(actor, id);
        audit(actor, id, "SPACE_UPDATED");
    }


    public List<GrantInput> grants(Principal actor, long id) {
        requireAdministrator(actor, id, null);
        return store.grants(id).stream().map(grant -> new GrantInput(grant.subjectType(), grant.subjectId(),
                grant.includeDescendants(), Action.fromMask(grant.actions()), grant.expiresAt())).toList();
    }

    public int activePublicShares(Principal actor, long id) {
        requireAdministrator(actor, id, null);
        return store.activePublicShares(id);
    }

    @Transactional(rollbackFor = Exception.class)
    public void replaceGrants(Principal actor, long id, UpdateGrants input) {
        requireAdministrator(actor, id, input.revision());
        store.replaceGrants(id, validatedGrants(input.grants()));
        if (input.revokePublicLinks()) revokePublicLinks(actor, id);
        store.bumpSpace(id);
        audit(actor, id, "SPACE_GRANTS_UPDATED");
    }

    public void revokePublicLinks(Principal actor, long id) {
        requireAdministrator(actor, id, null);
        int revoked = store.revokePublicShares(id, actor.userId());
        audit(actor, id, "SPACE_PUBLIC_SHARES_REVOKED_" + revoked);
    }

    public List<Long> administrators(Principal actor, long id) {
        requireAdministrator(actor, id, null);
        return store.admins(id);
    }

    @Transactional(rollbackFor = Exception.class)
    public void replaceAdministrators(Principal actor, long id, UpdateAdmins input) {
        Space space = requireAdministrator(actor, id, input.revision());
        replaceAdministrators(actor, space, input.admins(), false);
    }

    @Transactional(rollbackFor = Exception.class)
    public void recoverAdministrators(Principal actor, long id, UpdateAdmins input) {
        if (!actor.platformAdmin()) {
            throw exception(FORBIDDEN);
        }
        Space space = store.space(id, true);
        if (space == null) {
            throw exception(NOT_FOUND);
        }
        if (space.revision() != input.revision() || store.admins(id).stream().anyMatch(identity::enabledAccount)) {
            throw exception(CONFLICT);
        }
        replaceAdministrators(actor, space, input.admins(), true);
    }

    private void replaceAdministrators(Principal actor, Space space, List<Long> administrators, boolean recovery) {
        List<Long> admins = administrators.stream().distinct().toList();
        validateAdminCandidates(admins, recovery ? Set.copyOf(admins) : Set.copyOf(store.admins(space.id())), space.orgId(),
                space.visibility(), store.grants(space.id()));
        store.replaceAdmins(space.id(), admins);
        store.bumpSpace(space.id());
        audit(actor, space.id(), "SPACE_ADMINISTRATORS_UPDATED");
    }

    private Space requireAdministrator(Principal actor, long id, Long revision) {
        Space space = store.space(id, revision != null);
        if (space == null) {
            throw exception(NOT_FOUND);
        }
        if (!canManageSpace(actor, store.admins(id).contains(actor.userId()))) {
            get(actor, id);
            throw exception(FORBIDDEN);
        }
        if (revision != null && revision != space.revision()) {
            throw exception(CONFLICT);
        }
        if (revision != null && store.organizations().stream().noneMatch(org -> org.id() == space.orgId())) {
            throw exception(FORBIDDEN);
        }
        return space;
    }

    private List<Long> validatedAdmins(KbStore.Organization org, List<Long> admins) {
        List<Long> distinct = admins.stream().distinct().toList();
        if (distinct.isEmpty() || distinct.stream().anyMatch(id -> !activeAdministrator(org, id))) {
            throw invalidParamException("请保留至少一位有效的知识库管理员，实体组织的管理员须属于该组织");
        }
        return distinct;
    }

    private boolean activeAdministrator(KbStore.Organization org, long userId) {
        return identity.enabledAccount(userId)
                && (org.virtualOrg() || identity.resolve(userId).organizations().contains(org.id()));
    }

    private boolean canManageSpace(Principal actor, boolean libraryAdmin) {
        return actor.platformAdmin() || libraryAdmin;
    }

    public java.util.function.LongPredicate adminCandidates(Principal actor, Long spaceId, List<GrantInput> proposed) {
        if (spaceId == null) {
            long orgId = creationOrganization(actor, null).id();
            List<Grant> grants = validatedGrants(proposed);
            return user -> isAdminCandidate(user, orgId, Visibility.GRANTED, grants);
        }
        Space space = requireAdministrator(actor, spaceId, null);
        List<Grant> grants = store.grants(spaceId);
        return user -> isAdminCandidate(user, space.orgId(), space.visibility(), grants);
    }

    private void validateAdminCandidates(List<Long> admins, Set<Long> existing, long orgId,
                                         Visibility visibility, List<Grant> grants) {
        if (admins.isEmpty() || admins.stream().anyMatch(user -> !identity.enabledAccount(user)
                || !existing.contains(user) && !isAdminCandidate(user, orgId, visibility, grants))) {
            throw invalidParamException("请至少选择一位有效管理员，新管理员须在库级发现授权范围内");
        }
    }

    private boolean isAdminCandidate(long user, long orgId, Visibility visibility, List<Grant> grants) {
        return (KbAuthorization.spaceActions(identity.resolve(user), orgId, visibility, grants, Instant.now())
                & Action.DISCOVER.bit()) != 0;
    }

    private List<Grant> validatedGrants(Visibility visibility, Collection<GrantInput> grants) {
        Instant now = Instant.now();
        if (visibility == Visibility.GRANTED && grants.stream().noneMatch(grant ->
                grant.actions().contains(Action.DISCOVER) && (grant.expiresAt() == null || grant.expiresAt().isAfter(now)))) {
            throw invalidParamException("指定共享至少需要一项有效的发现授权");
        }
        return validatedGrants(grants);
    }

    private List<Grant> validatedGrants(Collection<GrantInput> grants) {
        if (grants.stream().map(grant -> Map.entry(grant.subjectType(), grant.subjectId())).distinct().count()
                != grants.size()) {
            throw invalidParamException("同一主体只能配置一项库级授权");
        }
        Set<Long> orgs = store.organizations().stream().map(KbStore.Organization::id).collect(Collectors.toSet());
        Set<Long> departments = store.departments().stream().map(KbStore.Department::id).collect(Collectors.toSet());
        for (GrantInput grant : grants) {
            boolean validSubject = switch (grant.subjectType()) {
                case SPACE_VISITOR -> false;
                case ORG -> orgs.contains(grant.subjectId());
                case DEPT -> departments.contains(grant.subjectId());
                case USER -> !grant.includeDescendants() && identity.enabledAccount(grant.subjectId());
            };
            if (!validSubject) {
                throw invalidParamException("授权主体无效");
            }
        }
        return grants.stream().map(grant -> new Grant(grant.subjectType(), grant.subjectId(),
                grant.includeDescendants(), Action.mask(grant.actions()), grant.expiresAt())).toList();
    }

    public List<Grant> validateNodeGrants(Collection<GrantInput> grants) {
        return validatedGrants(grants);
    }

    public boolean canReceiveContent(SpaceView space, long user, boolean admin, List<Grant> grants, Instant now) {
        return identity.enabledAccount(user) && KbAuthorization.limit(identity.resolve(user), admin, space.orgId(),
                space.visibility(), grants, now) != 0;
    }

    /** 只校验新增或延期的个人授权。已有的休眠规则可以原样保留或缩减，群组按成员实时合并。 */
    public void checkContentGrants(SpaceView space, List<Grant> previous, List<Grant> proposed, Instant now) {
        var existing = previous.stream().filter(g -> g.subjectType() == SubjectType.USER)
                .collect(Collectors.toMap(Grant::subjectId, g -> g));
        var grants = store.grants(space.id());
        var admins = store.admins(space.id());
        for (Grant grant : proposed) {
            if (grant.subjectType() != SubjectType.USER
                    || grant.expiresAt() != null && !grant.expiresAt().isAfter(now)) continue;
            Grant old = existing.get(grant.subjectId());
            long added = grant.actions();
            if (old != null && (old.expiresAt() == null || grant.expiresAt() != null
                    && !grant.expiresAt().isAfter(old.expiresAt()))) {
                added &= ~old.actions();
            }
            if (added == 0) continue;
            var reader = identity.resolve(grant.subjectId());
            long cap = KbAuthorization.limit(reader, admins.contains(reader.userId()), space.orgId(),
                    space.visibility(), grants, now);
            if ((added & ~cap) != 0) {
                throw invalidParamException("人员 {} 的操作超出当前库级权限，请先调整库级授权或移除超出项", grant.subjectId());
            }
        }
    }

    private void audit(Principal actor, long spaceId, String action) {
        Long orgId = actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
        store.audit(actor.userId(), orgId, spaceId, action);
    }

    private String description(String value) {
        return value == null ? "" : value.trim();
    }
}
