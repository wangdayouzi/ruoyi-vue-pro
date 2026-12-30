package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import java.util.*;

public final class ReviewDiff {
    private ReviewDiff() {}
    /** 行标识用于匹配，序号仅表示该行在两个版本中的位置，新增或删除时一侧为空。 */
    public record Change(String section, String rowKey, String field, String action, Object before, Object after,
                         Integer beforeNo, Integer afterNo) {}

    private static Integer position(Map<String, Object> row) {
        return row == null ? null : (Integer) row.get("序号");
    }

    public static List<Change> compare(ReviewForm a, ReviewForm b) {
        var changes = new ArrayList<Change>();
        var first = flatten(a);
        var last = flatten(b);
        Set<String> keys = new LinkedHashSet<>(first.keySet());
        keys.addAll(last.keySet());
        for (String key : keys) {
            var x = first.get(key);
            var y = last.get(key);
            Integer beforeNo = position(x);
            Integer afterNo = position(y);
            String[] parts = key.split(":", 2);
            if (x == null || y == null) {
                changes.add(new Change(parts[0], parts[1], "整行", x == null ? "新增" : "删除",
                        x, y, beforeNo, afterNo));
            } else {
                for (String field : x.keySet()) {
                    if (!Objects.equals(x.get(field), y.get(field))) {
                        changes.add(new Change(parts[0], parts[1], field, field.equals("序号") ? "排序" : "修改",
                                x.get(field), y.get(field), beforeNo, afterNo));
                    }
                }
            }
        }
        return changes;
    }

    public static List<Change> display(ReviewForm.Snapshot previous, ReviewForm.Snapshot current) {
        var raw = compare(previous == null ? null : previous.form(), current.form());
        return raw.stream().map(c -> new Change(c.section(), c.rowKey(), c.field(), c.action(),
                readable(c.before(), c.field(), previous), readable(c.after(), c.field(), current),
                c.beforeNo(), c.afterNo())).toList();
    }

    private static Object readable(Object value,String field,ReviewForm.Snapshot snapshot) {
        if (snapshot == null) return value;
        if ("指定回复人".equals(field)) return responderLabels(snapshot.form().response());
        if (value == null) return null;
        if(value instanceof Map<?,?> row) {
            Map<String,Object> result=new LinkedHashMap<>();
            row.forEach((k,v)->result.put(k.toString(),readable(v,k.toString(),snapshot)));
            return result;
        }
        return switch(field) {
            case "统计平台" -> snapshot.platformName();
            case "专题负责人" -> snapshot.sdName()+" (#"+value+")";
            case "QC" -> snapshot.qcName()+" (#"+value+")";
            case "关联对象" -> snapshot.form().items().stream().filter(x->x.itemKey().equals(value))
                    .map(ReviewForm.Item::content).filter(Objects::nonNull).findFirst().orElse("未关联");
            default -> value;
        };
    }

    private static String responderLabels(ReviewForm.Response response) {
        if (response == null) return null;
        String names = response.names();
        List<Long> ids = response.userIds();
        if (ids == null || ids.isEmpty()) return ReviewForm.filled(names) ? names : null;

        // 姓名快照按 ID 顺序拼接。旧数据缺项或姓名含顿号时分开展示，避免错配。
        String[] labels = names == null ? new String[0] : names.split("、", -1);
        boolean paired = labels.length == ids.size() && Arrays.stream(labels).allMatch(ReviewForm::filled)
                && ids.stream().allMatch(Objects::nonNull);
        StringJoiner result = new StringJoiner("、");
        for (int i = 0; i < ids.size(); i++) {
            Long id = ids.get(i);
            if (id != null) result.add(paired ? labels[i] + " (#" + id + ")" : "#" + id);
        }
        if (result.length() == 0) return ReviewForm.filled(names) ? names : null;
        if (!paired && ReviewForm.filled(names)) return names + "\n人员 ID " + result;
        return result.toString();
    }

    private static Map<String,Map<String,Object>> flatten(ReviewForm f) {
        Map<String,Map<String,Object>> rows = new LinkedHashMap<>();
        if (f == null) return rows;
        Map<String,Object> fields = new LinkedHashMap<>();
        fields.put("统计平台", f.platformCode());
        fields.put("专题负责人", f.sdUserId()); fields.put("QC", f.qcUserId());
        fields.put("审核日期", f.reviewDate()); fields.put("发送日期", f.sentDate()); fields.put("回复截止日期", f.dueDate());
        fields.put("按时提交", f.submittedOnTime()); fields.put("提交理由", f.submitReason());
        fields.put("按时审核", f.reviewedOnTime()); fields.put("审核理由", f.reviewReason());
        fields.put("页数匹配", f.pagesMatch()); fields.put("页数理由", f.pagesReason());
        fields.put("有发现项", f.hasFinding());
        var response=f.response();
        fields.put("需要回复",response==null?null:response.required());
        fields.put("指定回复人",response==null?null:response.userIds());
        fields.put("报告回复",response==null?null:response.text());
        fields.put("已全部回复",response==null?null:response.submitted());
        rows.put("报告:基本信息", fields);
        int i = 0;
        for (var row : f.items()) {
            var data = new LinkedHashMap<String,Object>();
            data.put("序号", ++i); data.put("类别", row.itemType()); data.put("审核内容", row.content());
            rows.put("审核内容:" + row.itemKey(), data);
        }
        i = 0;
        for (var row : f.findings()) {
            var data = new LinkedHashMap<String,Object>();
            data.put("序号", ++i); data.put("关联对象", row.itemKey()); data.put("分类", row.findingType());
            data.put("发现描述", row.description());
            data.put("回复", row.reply());
            data.put("回复人", row.replyAuthor());
            data.put("回复时间", row.answeredAt());
            data.put("首次回复时间", row.firstReplyTime());
            data.put("预计完成日期", row.expectedDate());
            data.put("延期原因", row.overdueReason());
            data.put("允许改为正常回复", row.normalReplyAllowed() ? "是" : null);
            data.put("QC 操作原因", row.adjustmentReason());
            rows.put("发现项:" + row.findingKey(), data);
        }
        return rows;
    }
}
