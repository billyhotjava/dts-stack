package com.yuzhi.dts.admin.repository;

import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public interface AdminKeycloakUserRepository
    extends JpaRepository<AdminKeycloakUser, Long>, JpaSpecificationExecutor<AdminKeycloakUser> {

    /** Normal directory writers can proceed concurrently. Batch repair excludes them one account at a time. */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = "select 1 from pg_advisory_xact_lock_shared(hashtext('dts:admin:department-directory'), 1)", nativeQuery = true)
    int lockDirectoryWriter();

    @Transactional(propagation = Propagation.MANDATORY)
    @Query(value = "select pg_try_advisory_xact_lock(hashtext('dts:admin:department-directory'), 1)", nativeQuery = true)
    boolean tryLockDirectoryRepair();

    @Modifying
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(
        value = """
            update admin_keycloak_user
               set dept_code = :deptCode, dept_name = :deptName, group_paths = cast(:groupPathsJson as jsonb)
             where id = :id and kc_id = :keycloakId
               and dept_code is not distinct from :expectedDeptCode
               and dept_name is not distinct from :expectedDeptName
               and coalesce(group_paths, cast('[]' as jsonb)) = cast(:expectedGroupPathsJson as jsonb)
            """,
        nativeQuery = true
    )
    int updateRepairedDepartment(
        @Param("id") Long id,
        @Param("keycloakId") String keycloakId,
        @Param("expectedDeptCode") String expectedDeptCode,
        @Param("expectedDeptName") String expectedDeptName,
        @Param("expectedGroupPathsJson") String expectedGroupPathsJson,
        @Param("deptCode") String deptCode,
        @Param("deptName") String deptName,
        @Param("groupPathsJson") String groupPathsJson
    );

    Optional<AdminKeycloakUser> findByKeycloakId(String keycloakId);

    Optional<AdminKeycloakUser> findByUsernameIgnoreCase(String username);

    Optional<AdminKeycloakUser> findByEmailIgnoreCase(String email);

    /** 按原始人员编码精确查找（区分大小写）；编码是人员身份的识别键。 */
    Optional<AdminKeycloakUser> findFirstByPersonCode(String personCode);

    /** 该部门下是否还有人员快照；组织删除保护据此判断。 */
    boolean existsByDeptCodeIgnoreCase(String deptCode);

    /**
     * 快照里是否已经有任何部门信息。
     *
     * <p>dept_code 是 2.2.3 才引入的列，需要一次 MDM 同步或 Keycloak 刷新回填。
     * 回填之前整列为 NULL，此时「该部门查不到人」并不代表部门为空，不能据此放行删除。
     */
    boolean existsByDeptCodeIsNotNull();

    Page<AdminKeycloakUser> findByUsernameContainingIgnoreCase(String username, Pageable pageable);

    Page<AdminKeycloakUser> findByMdmEnabled(int mdmEnabled, Pageable pageable);

    Page<AdminKeycloakUser> findByUsernameContainingIgnoreCaseAndMdmEnabled(String username, int mdmEnabled, Pageable pageable);

    @Query("select u from AdminKeycloakUser u where u.username is not null and lower(u.username) not in :excluded")
    Page<AdminKeycloakUser> findAllExcludingUsernames(@Param("excluded") Collection<String> excluded, Pageable pageable);

    @Query(
        "select u from AdminKeycloakUser u where u.username is not null and lower(u.username) not in :excluded" +
        " and (lower(u.username) like lower(concat('%', :username, '%'))" +
        " or lower(coalesce(u.personCode, '')) like lower(concat('%', :username, '%')))"
    )
    Page<AdminKeycloakUser> findByUsernameContainingIgnoreCaseExcludingUsernames(
        @Param("username") String username,
        @Param("excluded") Collection<String> excluded,
        Pageable pageable
    );

    @Query("select u from AdminKeycloakUser u where u.username is not null and lower(u.username) not in :excluded and u.mdmEnabled = :mdmEnabled")
    Page<AdminKeycloakUser> findByMdmEnabledExcludingUsernames(
        @Param("mdmEnabled") int mdmEnabled,
        @Param("excluded") Collection<String> excluded,
        Pageable pageable
    );

    @Query(
        "select u from AdminKeycloakUser u where u.username is not null and lower(u.username) not in :excluded" +
        " and (lower(u.username) like lower(concat('%', :username, '%'))" +
        " or lower(coalesce(u.personCode, '')) like lower(concat('%', :username, '%')))" +
        " and u.mdmEnabled = :mdmEnabled"
    )
    Page<AdminKeycloakUser> findByUsernameContainingIgnoreCaseAndMdmEnabledExcludingUsernames(
        @Param("username") String username,
        @Param("mdmEnabled") int mdmEnabled,
        @Param("excluded") Collection<String> excluded,
        Pageable pageable
    );

    @Query("select u from AdminKeycloakUser u where lower(u.username) in :usernames")
    List<AdminKeycloakUser> findByUsernameInIgnoreCase(@Param("usernames") Collection<String> usernames);

    /**
     * 按 Keycloak 角色名（不区分大小写）找快照用户名。
     *
     * <p>realm_roles 是 jsonb 数组，这里在数据库侧转成文本后按 {@code "%\"role\"%"} 匹配，
     * 避免在 JPA Criteria 里对 jsonb 做类型转换，也避免整表读进内存。
     *
     * @param escapedRoleKey 已转义 LIKE 通配符的小写角色名
     */
    @Query(
        value = """
            select lower(u.username)
              from admin_keycloak_user u
             where u.username is not null
               and u.realm_roles is not null
               and lower(cast(u.realm_roles as text)) like ('%"' || :escapedRoleKey || '"%') escape '\\'
            """,
        nativeQuery = true
    )
    List<String> findUsernamesHavingRealmRole(@Param("escapedRoleKey") String escapedRoleKey);

    default Page<AdminKeycloakUser> findRoleAssignmentCandidates(
        String username,
        String fullName,
        String deptPath,
        Boolean inRole,
        Collection<String> roleKeys,
        Collection<String> excluded,
        Pageable pageable
    ) {
        return findRoleAssignmentCandidates(username, fullName, deptPath, inRole, null, roleKeys, excluded, pageable);
    }

    @Query(
        value = """
            select *
              from admin_keycloak_user u
             where u.username is not null
               and lower(u.username) not in (:excluded)
               and (cast(:username as text) is null or lower(u.username) like lower(concat('%', cast(:username as text), '%')))
               and (cast(:fullName as text) is null or lower(coalesce(u.full_name, '')) like lower(concat('%', cast(:fullName as text), '%')))
               and (
                   cast(:deptPath as text) is null
                   or exists (
                       select 1
                         from jsonb_array_elements_text(coalesce(u.group_paths, '[]'::jsonb)) as gp(path)
                        where lower(gp.path) = lower(cast(:deptPath as text))
                           or lower(gp.path) like lower(concat(cast(:deptPath as text), '/%'))
                   )
               )
               and (
                   cast(:inRole as boolean) is null
                   or exists (
                       select 1
                         from admin_role_member m
                        where lower(m.username) = lower(u.username)
                          and lower(m.role) in (:roleKeys)
                   ) = cast(:inRole as boolean)
               )
               and (cast(:enabled as boolean) is null or u.enabled = cast(:enabled as boolean))
             order by lower(u.username)
            """,
        countQuery = """
            select count(*)
              from admin_keycloak_user u
             where u.username is not null
               and lower(u.username) not in (:excluded)
               and (cast(:username as text) is null or lower(u.username) like lower(concat('%', cast(:username as text), '%')))
               and (cast(:fullName as text) is null or lower(coalesce(u.full_name, '')) like lower(concat('%', cast(:fullName as text), '%')))
               and (
                   cast(:deptPath as text) is null
                   or exists (
                       select 1
                         from jsonb_array_elements_text(coalesce(u.group_paths, '[]'::jsonb)) as gp(path)
                        where lower(gp.path) = lower(cast(:deptPath as text))
                           or lower(gp.path) like lower(concat(cast(:deptPath as text), '/%'))
                   )
               )
               and (
                   cast(:inRole as boolean) is null
                   or exists (
                       select 1
                         from admin_role_member m
                        where lower(m.username) = lower(u.username)
                          and lower(m.role) in (:roleKeys)
                   ) = cast(:inRole as boolean)
               )
               and (cast(:enabled as boolean) is null or u.enabled = cast(:enabled as boolean))
            """,
        nativeQuery = true
    )
    Page<AdminKeycloakUser> findRoleAssignmentCandidates(
        @Param("username") String username,
        @Param("fullName") String fullName,
        @Param("deptPath") String deptPath,
        @Param("inRole") Boolean inRole,
        @Param("enabled") Boolean enabled,
        @Param("roleKeys") Collection<String> roleKeys,
        @Param("excluded") Collection<String> excluded,
        Pageable pageable
    );
}
