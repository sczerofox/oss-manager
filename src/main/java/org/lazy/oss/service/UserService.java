package org.lazy.oss.service;

import org.lazy.oss.data.vo.LoginVO;
import org.lazy.oss.data.vo.UserCheckVO;
import org.lazy.oss.data.vo.UserPasswordChangeVO;
import org.lazy.oss.data.vo.UserResetVO;
import org.lazy.oss.data.vo.UserVO;

/** 账号读取与登录校验。 */
public interface UserService {

    UserVO profile();

    /** 未认证检测账号是否存在且信息完整；异常情况以 normal=false 的文本结果返回。 */
    UserCheckVO check();

    LoginVO login(String username, String password);

    LoginVO renew(String username, String password);

    /** 未认证创建唯一账号；已存在账号或 file.json 非空时拒绝。 */
    UserVO create(String username, String password);

    /** 修改口令；第二次修改会清空全部数据。 */
    UserPasswordChangeVO changePassword(String username, String oldPassword, String newPassword);

    /** 未认证重置账号：清空数据根业务数据并重建空骨架。 */
    UserResetVO reset();

    /** 校验请求令牌；无效抛 OSS-018，过期抛 OSS-019。 */
    void authenticate(String token);

    /** 校验当前账号口令（用于危险操作前的手动口令确认）；口令为空抛 OSS-001，不正确抛 OSS-020。 */
    void verifyPassword(String password);
}
