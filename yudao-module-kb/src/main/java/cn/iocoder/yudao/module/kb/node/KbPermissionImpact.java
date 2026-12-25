package cn.iocoder.yudao.module.kb.node;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService.Reader;
import cn.iocoder.yudao.module.kb.node.KbNodeService.Tree;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.AclMode;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.Node;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import cn.iocoder.yudao.module.kb.node.KbPermissionPreview.Snapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public final class KbPermissionImpact {

    private static final int EXAMPLES = 8;

    private KbPermissionImpact() {
    }

    public record MemberChange(long id, String name, Set<Action> lost, Set<Action> gained) {
    }

    public record Summary(int members, int folders, int documents, int independent,
                          List<MemberChange> examples, List<String> locations) {
    }

    // 继承链上的内容结果相同。每个人只需计算根和独立授权节点，按区段合计受影响的内容。
    private static final class Segment {
        final Long id;
        final List<String> locations = new ArrayList<>();
        int folders;
        int documents;
        boolean changed;

        Segment(Long id) {
            this.id = id;
        }

        long actions(Tree tree) {
            // 发现仅影响库列表，不能把内容 ACL 变化解释为失去库级发现资格。
            long actions = id == null ? tree.rootActions() : tree.actions(id);
            return (actions & Action.VIEW.bit()) != 0 ? actions & ~Action.DISCOVER.bit() : 0;
        }
    }

    private static List<Segment> segments(Tree tree, Long root) {
        var children = tree.items().values().stream().filter(n -> !n.draft() && n.recycledAt() == null)
                .collect(Collectors.groupingBy(n -> n.parentId() == null ? 0L : n.parentId()));
        record Visit(Node node, Segment parent) {
        }
        var queue = new ArrayDeque<Visit>();
        var segments = new ArrayList<Segment>();
        if (root == null) {
            var start = new Segment(null);
            segments.add(start);
            children.getOrDefault(0L, List.of()).forEach(node -> queue.add(new Visit(node, start)));
        } else if (tree.path(root).stream().noneMatch(Node::draft)) {
            queue.add(new Visit(tree.items().get(root), null));
        }
        Set<Long> visited = new HashSet<>();
        while (!queue.isEmpty()) {
            var visit = queue.remove();
            Node node = visit.node();
            if (!visited.add(node.id())) continue;
            Segment section = visit.parent();
            if (section == null || node.aclMode() == AclMode.EXPLICIT) {
                section = new Segment(node.id());
                segments.add(section);
            }
            if (node.type() == NodeType.FOLDER) section.folders++;
            else section.documents++;
            if (section.locations.size() < EXAMPLES) section.locations.add(node.title());
            for (var child : children.getOrDefault(node.id(), List.of())) queue.add(new Visit(child, section));
        }
        return segments;
    }

    static Summary calculate(Snapshot before, Snapshot after, Long root, List<Reader> readers) {
        var sections = segments(before.tree(), root);
        var examples = new ArrayList<MemberChange>();
        int members = 0;
        for (Reader reader : readers) {
            var previous = before.forReader(reader.principal(), Set.of());
            var next = after.forReader(reader.principal(), Set.of());
            long oldCap = Action.mask(previous.space().actions());
            long newCap = Action.mask(next.space().actions());
            if ((oldCap | newCap) == 0) continue;
            long lost = root == null ? oldCap & ~newCap : 0;
            long gained = root == null ? newCap & ~oldCap : 0;
            for (Segment section : sections) {
                long from = section.actions(previous);
                long to = section.actions(next);
                if (from == to) continue;
                section.changed = true;
                lost |= from & ~to;
                gained |= to & ~from;
            }
            if ((lost | gained) == 0) continue;
            members++;
            if (examples.size() < EXAMPLES) {
                examples.add(new MemberChange(reader.principal().userId(), reader.name(),
                        Action.fromMask(lost), Action.fromMask(gained)));
            }
        }
        var changed = sections.stream().filter(s -> s.changed).toList();
        var locations = changed.stream().sorted(Comparator.comparing(s -> s.id == null))
                .flatMap(s -> s.locations.stream()).limit(EXAMPLES).toList();
        int independent = (int) changed.stream().filter(s -> s.id != null
                && before.tree().items().get(s.id).aclMode() == AclMode.EXPLICIT).count();
        return new Summary(members, changed.stream().mapToInt(s -> s.folders).sum(),
                changed.stream().mapToInt(s -> s.documents).sum(), independent, examples, locations);
    }
}
