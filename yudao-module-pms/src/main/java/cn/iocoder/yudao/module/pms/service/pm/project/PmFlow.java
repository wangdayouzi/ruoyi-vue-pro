package cn.iocoder.yudao.module.pms.service.pm.project;

import java.util.*;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

public record PmFlow(Long id,String code,String name,String color,int statusType,boolean defaultStatus,
                     String allowedNext,Long replacement,Long count,boolean review, Long handlerUserId) {
    public PmFlow(Long id,String code,String name,String color,int statusType,boolean defaultStatus,
                  String allowedNext,Long replacement,Long count,boolean review) {
        this(id,code,name,color,statusType,defaultStatus,allowedNext,replacement,count,review,null);
    }
    public String mode() {
        return !review ? null : handlerUserId==null ? "TASK" : "PROJECT";
    }
    public static void validate(List<PmFlow> rows) {
        if (rows==null || rows.isEmpty() || rows.size()>80) throw invalidParamException("请设置任务状态");
        if (rows.stream().anyMatch(r->r.review && r.statusType!=2))
            throw invalidParamException("只有进行中状态可以指定处理人");
        if (rows.stream().noneMatch(r->r.statusType==2 && !r.review))
            throw invalidParamException("请保留一个普通进行中状态，用于汇总子任务");
        Set<String> keys=new HashSet<>(), names=new HashSet<>(), reachable=new HashSet<>();
        for (var row:rows) {
            if (row.code==null || !row.code.matches("[a-zA-Z0-9_-]{1,50}") || !keys.add(row.code)
                    || row.name==null || row.name.isBlank() || row.name.length()>50 || !names.add(row.name.trim())
                    || row.statusType<1 || row.statusType>3 || row.defaultStatus && row.statusType!=1
                    || row.color!=null && !row.color.matches("#[A-Fa-f0-9]{6}"))
                throw invalidParamException("请检查状态名称、颜色、分类和默认状态");
            if (row.defaultStatus) reachable.add(row.code);
        }
        if (reachable.size()!=1) throw invalidParamException("必须指定唯一未开始类默认状态");
        for (var row:rows)
            if (row.allowedNext!=null && !row.allowedNext.isBlank() &&
                    !keys.containsAll(Arrays.asList(row.allowedNext.split(",")))) throw invalidParamException("流转目标已停用");
        for (int i=0;i<rows.size();i++) for (var row:rows) {
            if (!reachable.contains(row.code)) continue;
            if (row.allowedNext==null || row.allowedNext.isBlank()) reachable.addAll(keys);
            else reachable.addAll(Arrays.asList(row.allowedNext.split(",")));
        }
        Set<String> finish=new HashSet<>();
        for(var row:rows) if(row.statusType==3) finish.add(row.code);
        for(int i=0;i<rows.size();i++) for(var row:rows)
            if(!finish.isEmpty() && (row.allowedNext==null || row.allowedNext.isBlank()
                    || Arrays.stream(row.allowedNext.split(",")).anyMatch(finish::contains))) finish.add(row.code);
        for(var row:rows) if(row.review && (!reachable.contains(row.code) || !finish.contains(row.code)))
            throw invalidParamException("请检查「"+row.name+"」的进入和完成路径");
        if (rows.stream().noneMatch(r->r.statusType==3 && reachable.contains(r.code)))
            throw invalidParamException("默认状态必须能流转到已完成");
    }
}
