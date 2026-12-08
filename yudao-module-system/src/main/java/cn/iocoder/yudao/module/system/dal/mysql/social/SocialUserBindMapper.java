package cn.iocoder.yudao.module.system.dal.mysql.social;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.system.dal.dataobject.social.SocialUserBindDO;
import cn.iocoder.yudao.module.system.dal.dataobject.user.AdminUserDO;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 社交用户绑定 Mapper
 *
 * @author 芋道源码
 */
@Mapper
public interface SocialUserBindMapper extends BaseMapperX<SocialUserBindDO> {

    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            SELECT DISTINCT u.id, u.tenant_id
            FROM system_social_user su
            JOIN system_social_user_bind b ON b.social_user_id = su.id AND b.tenant_id = su.tenant_id
            JOIN system_users u ON u.id = b.user_id AND u.tenant_id = b.tenant_id
            WHERE su.deleted = 0 AND b.deleted = 0 AND u.deleted = 0
              AND su.type = #{socialType} AND b.social_type = #{socialType} AND b.user_type = #{userType}
              AND su.openid IN (#{openid}, #{unionid})
            """)
    List<AdminUserDO> selectDingTalkLoginAccounts(@Param("socialType") Integer socialType,
            @Param("userType") Integer userType,
            @Param("openid") String openid,
            @Param("unionid") String unionid);

    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            SELECT u.id, u.tenant_id FROM system_users u
            WHERE u.deleted = 0 AND u.tenant_id IN (#{tenantId}, #{otherTenantId})
              AND u.dingtalk_user_id = #{dingTalkUserId}
            UNION
            SELECT u.id, u.tenant_id FROM system_social_user su
            JOIN system_social_user_bind b ON b.social_user_id = su.id AND b.tenant_id = su.tenant_id
            JOIN system_users u ON u.id = b.user_id AND u.tenant_id = b.tenant_id
            WHERE su.deleted = 0 AND b.deleted = 0 AND u.deleted = 0
              AND su.tenant_id IN (#{tenantId}, #{otherTenantId})
              AND su.type = #{socialType} AND b.social_type = #{socialType} AND b.user_type = #{userType}
              AND su.openid IN (#{dingTalkUserId}, #{openid})
            """)
    List<AdminUserDO> selectCompanyDingTalkAccounts(@Param("tenantId") Long tenantId,
            @Param("otherTenantId") Long otherTenantId, @Param("socialType") Integer socialType,
            @Param("userType") Integer userType, @Param("dingTalkUserId") String dingTalkUserId,
            @Param("openid") String openid);

    default void deleteByUserTypeAndUserIdAndSocialType(Integer userType, Long userId, Integer socialType) {
        delete(new LambdaQueryWrapperX<SocialUserBindDO>()
                .eq(SocialUserBindDO::getUserType, userType)
                .eq(SocialUserBindDO::getUserId, userId)
                .eq(SocialUserBindDO::getSocialType, socialType));
    }

    default void deleteByUserTypeAndSocialUserId(Integer userType, Long socialUserId) {
        delete(new LambdaQueryWrapperX<SocialUserBindDO>()
                .eq(SocialUserBindDO::getUserType, userType)
                .eq(SocialUserBindDO::getSocialUserId, socialUserId));
    }

    default SocialUserBindDO selectByUserTypeAndSocialUserId(Integer userType, Long socialUserId) {
        return selectOne(SocialUserBindDO::getUserType, userType,
                SocialUserBindDO::getSocialUserId, socialUserId);
    }

    default List<SocialUserBindDO> selectListByUserIdAndUserType(Long userId, Integer userType) {
        return selectList(new LambdaQueryWrapperX<SocialUserBindDO>()
                .eq(SocialUserBindDO::getUserId, userId)
                .eq(SocialUserBindDO::getUserType, userType));
    }

    default List<SocialUserBindDO> selectListByUserTypeAndSocialType(Integer userType, Integer socialType) {
        return selectList(new LambdaQueryWrapperX<SocialUserBindDO>()
                .eq(SocialUserBindDO::getUserType, userType)
                .eq(SocialUserBindDO::getSocialType, socialType));
    }

    default SocialUserBindDO selectByUserIdAndUserTypeAndSocialType(Long userId, Integer userType, Integer socialType) {
        return selectOne(new LambdaQueryWrapperX<SocialUserBindDO>()
                .eq(SocialUserBindDO::getUserId, userId)
                .eq(SocialUserBindDO::getUserType, userType)
                .eq(SocialUserBindDO::getSocialType, socialType));
    }

}
