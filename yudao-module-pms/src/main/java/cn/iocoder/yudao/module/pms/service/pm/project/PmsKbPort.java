package cn.iocoder.yudao.module.pms.service.pm.project;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

public interface PmsKbPort {
    record Target(long spaceId, Long parentId, String path) {}
    List<Target> targets(long tenantId, long uid);
    long draft(long tenantId, long uid, Target target, String title, String filename, byte[] bytes, UUID request) throws IOException;
}
