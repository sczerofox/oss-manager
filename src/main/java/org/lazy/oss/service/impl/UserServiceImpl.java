package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.data.vo.LoginVO;
import org.lazy.oss.data.vo.UserCheckVO;
import org.lazy.oss.data.vo.UserPasswordChangeVO;
import org.lazy.oss.data.vo.UserResetVO;
import org.lazy.oss.data.vo.UserVO;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.UserEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.SqliteDatabase;
import org.lazy.oss.io.repository.ConfigRepository;
import org.lazy.oss.io.repository.FileIndexRepository;
import org.lazy.oss.io.repository.UserRepository;
import org.lazy.oss.service.DataRootService;
import org.lazy.oss.service.UserService;
import org.lazy.oss.util.IdUtils;
import org.lazy.oss.util.NameUtils;
import org.lazy.oss.util.PasswordUtils;
import org.lazy.oss.util.TimeUtils;
import org.lazy.oss.util.TokenUtils;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** 单账号的创建、登录校验与一次性口令修改；明文口令不落盘，只比对 PBKDF2 摘要。 */
@Service
public class UserServiceImpl implements UserService {

    private static final List<String> RESET_DIRECTORIES =
            List.of("data", "repository", "temp", "trash");
    private static final String USER_DELETED_MESSAGE =
            "删除用户成功，使用user create <username> 或者http创建用户";

    private final UserRepository userRepository;
    private final ConfigRepository configRepository;
    private final FileIndexRepository fileIndexRepository;
    private final DataRootService dataRootService;
    private final DataRootPaths paths;
    private final SqliteDatabase database;

    public UserServiceImpl(UserRepository userRepository, ConfigRepository configRepository,
                           FileIndexRepository fileIndexRepository,
                           DataRootService dataRootService, DataRootPaths paths,
                           SqliteDatabase database) {
        this.userRepository = userRepository;
        this.configRepository = configRepository;
        this.fileIndexRepository = fileIndexRepository;
        this.dataRootService = dataRootService;
        this.paths = paths;
        this.database = database;
    }

    @Override
    public UserVO profile() {
        UserEntity user = userRepository.load();
        if (!user.hasAccount()) {
            throw new BizException(ErrorCode.NO_CURRENT_USER, "还没有账号");
        }
        return toVO(user);
    }

    @Override
    public UserCheckVO check() {
        try {
            UserEntity user = userRepository.load();
            if (!user.hasAccount()) {
                return new UserCheckVO(false, "",
                        "用户信息是否正常: 异常，未创建用户", false);
            }
            boolean complete = user.userId() != null && !user.userId().isBlank()
                    && user.passwordHash() != null && !user.passwordHash().isBlank()
                    && user.passwordSalt() != null && !user.passwordSalt().isBlank();
            if (!complete) {
                return new UserCheckVO(false, user.username(),
                        "用户信息是否正常: 异常，用户信息不完整", user.passwordChanged());
            }
            return new UserCheckVO(true, user.username(),
                    "用户信息是否正常: 正常，用户名: " + user.username(), user.passwordChanged());
        } catch (BizException e) {
            return new UserCheckVO(false, "",
                    "用户信息是否正常: 异常，用户信息读取失败：" + e.getMessage(), false);
        }
    }

    /**
     * 单账号创建：未认证。已有账号或 file.json 内已有文件记录时拒绝。
     * 创建后清空当前 Bucket / Project，避免旧上下文残留。
     */
    @Override
    public synchronized UserVO create(String username, String password) {
        String name = username == null ? "" : username.trim();
        NameUtils.validateUsername(name);
        if (password == null || password.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "口令不能为空");
        }
        UserEntity existing = userRepository.load();
        if (existing.hasAccount()) {
            throw new BizException(ErrorCode.ALREADY_EXISTS, "已经存在用户：" + existing.username());
        }
        if (!fileIndexRepository.load().files().isEmpty()) {
            throw new BizException(ErrorCode.ALREADY_EXISTS,
                    "数据中已有文件记录，不能创建用户");
        }

        String now = TimeUtils.nowIso();
        String salt = PasswordUtils.newSaltHex();
        ConfigEntity config = configRepository.load();
        UserEntity created = new UserEntity(1,
                IdUtils.userId(),
                name,
                PasswordUtils.hashHex(password, salt),
                salt,
                IdUtils.token(),
                now,
                TimeUtils.plusSecondsIso(config.tokenTtlSeconds()),
                "",
                "",
                now,
                now,
                "",
                false,
                "");
        userRepository.save(created);
        configRepository.save(config.withCurrent(name, "", ""));
        return toVO(created);
    }

    /**
     * 修改口令：先验证用户名和旧口令；第二次修改（用户仍存在且 passwordChanged=true）
     * 直接清空全部业务数据。第一次修改保留 token 与当前上下文。
     */
    @Override
    public synchronized UserPasswordChangeVO changePassword(String username, String oldPassword,
                                                            String newPassword) {
        UserEntity user = verify(username, oldPassword);
        if (user.passwordChanged()) {
            resetAllData();
            return new UserPasswordChangeVO(user.username(), false, true, USER_DELETED_MESSAGE);
        }
        if (newPassword == null || newPassword.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "新口令不能为空");
        }
        String salt = PasswordUtils.newSaltHex();
        String now = TimeUtils.nowIso();
        userRepository.save(user.withPassword(
                PasswordUtils.hashHex(newPassword, salt), salt, now));
        return new UserPasswordChangeVO(user.username(), true, false,
                "口令修改成功，再次修改将删除全部数据");
    }

    /** 重置账号：无需 token；删除 data/repository/temp/trash 后重建空骨架，log 保留。 */
    @Override
    public synchronized UserResetVO reset() {
        UserEntity user = userRepository.load();
        String username = user.hasAccount() ? user.username() : "";
        resetAllData();
        return new UserResetVO(username, true, USER_DELETED_MESSAGE);
    }

    @Override
    public LoginVO login(String username, String password) {
        UserEntity user = verify(username, password);
        String now = TimeUtils.nowIso();
        String token = user.token();
        String issuedAt = user.tokenIssuedAt();
        String expiresAt = user.tokenExpiresAt();
        if (!hasUsableToken(user)) {
            token = IdUtils.token();
            issuedAt = now;
            expiresAt = TimeUtils.plusSecondsIso(configRepository.load().tokenTtlSeconds());
        }
        UserEntity updated = user.withLogin(token, issuedAt, expiresAt, now);
        userRepository.save(updated);
        return toLoginVO(updated);
    }

    @Override
    public LoginVO renew(String username, String password) {
        UserEntity user = verify(username, password);
        String now = TimeUtils.nowIso();
        UserEntity updated = user.withSession(IdUtils.token(), now,
                TimeUtils.plusSecondsIso(configRepository.load().tokenTtlSeconds()), now);
        userRepository.save(updated);
        return toLoginVO(updated);
    }

    @Override
    public void authenticate(String token) {
        if (token == null || token.isBlank()) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "缺少访问令牌");
        }
        UserEntity user = userRepository.load();
        if (!user.hasAccount() || user.token() == null || user.token().isBlank()
                || !TokenUtils.matches(user.token(), token)) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "访问令牌无效");
        }
        if (TimeUtils.isExpired(user.tokenExpiresAt())) {
            throw new BizException(ErrorCode.TOKEN_EXPIRED, "登录令牌已过期，请重新登录或续期");
        }
    }

    @Override
    public void verifyPassword(String password) {
        if (password == null || password.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "口令不能为空");
        }
        UserEntity user = userRepository.load();
        if (!user.hasAccount()) {
            throw new BizException(ErrorCode.LOGIN_FAILED, "还没有账号");
        }
        if (!PasswordUtils.verify(password, user.passwordSalt(), user.passwordHash())) {
            throw new BizException(ErrorCode.LOGIN_FAILED, "口令不正确");
        }
    }

    private UserEntity verify(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "用户名和口令都不能为空");
        }
        UserEntity user = userRepository.load();
        if (!user.hasAccount()) {
            throw new BizException(ErrorCode.LOGIN_FAILED, "还没有账号");
        }
        boolean matched = user.username().equals(username)
                && PasswordUtils.verify(password, user.passwordSalt(), user.passwordHash());
        if (!matched) {
            throw new BizException(ErrorCode.LOGIN_FAILED);
        }
        return user;
    }

    private void resetAllData() {
        // 先关闭 SQLite 连接释放 data/oss.db 文件锁，再删除目录并重建空数据根
        database.close();
        for (String directory : RESET_DIRECTORIES) {
            deleteRecursively(paths.root().resolve(directory));
        }
        dataRootService.initialize();
    }

    private void deleteRecursively(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR,
                    "删除数据失败：" + directory + "，" + e.getMessage());
        }
    }

    private boolean hasUsableToken(UserEntity user) {
        return user.token() != null && !user.token().isBlank()
                && !TimeUtils.isExpired(user.tokenExpiresAt());
    }

    private UserVO toVO(UserEntity user) {
        return new UserVO(user.username(), user.userId(),
                user.currentBucket(), user.currentProject(),
                user.createdAt(), user.updatedAt(), user.lastLoginAt(),
                user.passwordHash() != null && !user.passwordHash().isBlank(),
                user.avatarOrEmpty());
    }

    private LoginVO toLoginVO(UserEntity user) {
        return new LoginVO(user.username(), user.userId(), user.token(),
                user.tokenIssuedAt(), user.tokenExpiresAt(),
                user.currentBucket(), user.currentProject(),
                user.createdAt(), user.updatedAt(), user.lastLoginAt(),
                user.passwordHash() != null && !user.passwordHash().isBlank(),
                user.avatarOrEmpty());
    }
}
