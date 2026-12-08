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

    String SHARED_RULES = "SELECT id, tenant_id, name, code FROM infra_number_rule"
            + " WHERE deleted = 0 AND status = 0 AND tenant_id > 0";

    @Select(SHARED_RULES + " ORDER BY name, tenant_id, id")
    List<SharedRule> selectSharedRules();

    @Select(SHARED_RULES + " AND id = #{id}")
    SharedRule selectSharedRule(@Param("id") long id);
}
