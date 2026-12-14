package cn.iocoder.yudao.module.infra.dal.mysql.number;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.infra.api.number.NumberRuleApi.SharedRule;
import cn.iocoder.yudao.module.infra.dal.dataobject.number.NumberRuleDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface NumberRuleMapper extends BaseMapperX<NumberRuleDO> {
    default NumberRuleDO selectByCode(String code) {
        return selectOne(NumberRuleDO::getCode, code);
    }

    @Select("SELECT * FROM infra_number_rule WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    NumberRuleDO selectForUpdate(@Param("id") Long id);

    @Select("SELECT * FROM infra_number_rule WHERE tenant_id = #{tenantId} AND code = #{code}"
            + " AND deleted = 0 FOR UPDATE")
    NumberRuleDO selectByCodeForUpdate(@Param("tenantId") Long tenantId, @Param("code") String code);

    String SHARED_RULES = "SELECT id, tenant_id, name, code FROM infra_number_rule"
            + " WHERE deleted = 0 AND status = 0 AND built_in = false";

    @Select(SHARED_RULES + " ORDER BY name, tenant_id, id")
    List<SharedRule> selectSharedRules();

    @Select(SHARED_RULES + " AND id = #{id}")
    SharedRule selectSharedRule(@Param("id") long id);

    @Select("SELECT tenant_id FROM infra_number_rule WHERE id = #{id} AND deleted = 0 AND status = 0")
    Long selectEnabledRuleTenant(@Param("id") long id);
}
