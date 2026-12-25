package cn.iocoder.yudao.module.kb.auth;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Shared rules for discovering a space and computing its content action limit. */
public final class KbAuthorization {

    private KbAuthorization() {
    }

    public enum Action {
        DISCOVER, VIEW, PREVIEW, DOWNLOAD, UPLOAD, EDIT, PUBLISH, DELETE, MOVE, GRANT, ARCHIVE, SHARE, COMMENT;

        public long bit() {
            return 1L << ordinal();
        }

        public static long mask(Set<Action> actions) {
            return actions.stream().mapToLong(Action::bit).reduce(0, (left, right) -> left | right);
        }

        public static Set<Action> fromMask(long mask) {
            Set<Action> actions = EnumSet.noneOf(Action.class);
            for (Action action : values()) {
                if ((mask & action.bit()) != 0) {
                    actions.add(action);
                }
            }
            return actions;
        }
    }

    public enum Visibility { ORGANIZATION, GRANTED, INTERNAL }
    public enum SubjectType { ORG, DEPT, USER, SPACE_VISITOR }

    public record Principal(long userId, boolean platformAdmin, Set<Long> organizations,
                            Set<Long> ancestorOrganizations, Set<Long> departments,
                            Set<Long> ancestorDepartments, Set<Long> administeredOrganizations) {
        public boolean onboarded() {
            return !organizations.isEmpty() || platformAdmin;
        }
    }

    public record Grant(SubjectType subjectType, long subjectId, boolean includeDescendants,
                        long actions, Instant expiresAt) {
    }

    public static boolean matches(Principal actor, Grant grant, Instant now) {
        if (grant.expiresAt() != null && !grant.expiresAt().isAfter(now)) {
            return false;
        }
        return switch (grant.subjectType()) {
            case SPACE_VISITOR -> true;
            case USER -> actor.userId() == grant.subjectId();
            case ORG -> actor.organizations().contains(grant.subjectId())
                    || grant.includeDescendants() && actor.ancestorOrganizations().contains(grant.subjectId());
            case DEPT -> actor.departments().contains(grant.subjectId())
                    || grant.includeDescendants() && actor.ancestorDepartments().contains(grant.subjectId());
        };
    }

    public static long limit(Principal actor, boolean libraryAdmin, long orgId, Visibility visibility,
                             List<Grant> grants, Instant now) {
        return actor.platformAdmin() || libraryAdmin ? Action.mask(EnumSet.allOf(Action.class))
                : spaceActions(actor, orgId, visibility, grants, now);
    }

    public static long spaceActions(Principal actor, long orgId, Visibility visibility, List<Grant> grants, Instant now) {
        if (visibility == Visibility.ORGANIZATION && !actor.organizations().contains(orgId)) {
            return 0;
        }
        long actions = visibility == Visibility.INTERNAL
                ? Action.mask(EnumSet.of(Action.DISCOVER, Action.VIEW, Action.PREVIEW)) : 0;
        for (Grant grant : grants) {
            if (matches(actor, grant, now)) {
                actions |= grant.actions();
            }
        }
        if ((actions & Action.DISCOVER.bit()) == 0) {
            return 0;
        }
        return actions;
    }
}
