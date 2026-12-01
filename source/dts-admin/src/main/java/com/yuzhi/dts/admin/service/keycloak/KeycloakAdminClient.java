package com.yuzhi.dts.admin.service.keycloak;

import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakGroupDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakRoleDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface KeycloakAdminClient {

    List<KeycloakUserDTO> listUsers(int first, int max, String accessToken);

    /** Authoritative authorization facts: implementations must not use username/snapshot fallbacks. */
    default Optional<CurrentUser> currentUser(String stableId, String accessToken) {
        throw new IllegalStateException("Authoritative directory is unavailable");
    }
    default List<KeycloakUserDTO> currentRoleMembers(String role, String accessToken) {
        throw new IllegalStateException("Authoritative directory is unavailable");
    }
    record CurrentUser(KeycloakUserDTO user, List<String> roles) {}

    /**
     * Fuzzy search users by keyword (username/fullName/email depending on Keycloak implementation).
     */
    List<KeycloakUserDTO> searchUsers(String keyword, String accessToken);

    Optional<KeycloakUserDTO> findByUsername(String username, String accessToken);

    default Optional<KeycloakUserDTO> findByUsernameStrict(String username, String accessToken) {
        return findByUsername(username, accessToken);
    }

    Optional<KeycloakUserDTO> findById(String userId, String accessToken);

    /** Read the exact account by stable ID. Only a confirmed missing account is empty. */
    default Optional<KeycloakUserDTO> findByIdStrict(String userId, String accessToken) {
        throw new IllegalStateException("Keycloak 稳定账号读取不可用");
    }

    KeycloakUserDTO createUser(KeycloakUserDTO payload, String accessToken);

    KeycloakUserDTO updateUser(String userId, KeycloakUserDTO payload, String accessToken);

    /**
     * Replace the attribute map of an account that was just read. The identity fields of {@code current} are sent back
     * unchanged because Keycloak 26 removes a missing email; the account status is left out so it stays as it is.
     */
    default void replaceUserAttributes(KeycloakUserDTO current, Map<String, List<String>> attributes, String accessToken) {
        throw new IllegalStateException("Keycloak 用户属性写入不可用");
    }

    void deleteUser(String userId, String accessToken);

    void resetPassword(String userId, String newPassword, boolean temporary, String accessToken);

    List<KeycloakGroupDTO> listGroups(String accessToken);

    Optional<KeycloakGroupDTO> findGroup(String groupId, String accessToken);

    /**
     * Resolve a group by its full path (e.g., "/S10/部门A/科室B").
     */
    Optional<KeycloakGroupDTO> findGroupByPath(String path, String accessToken);

    KeycloakGroupDTO createGroup(KeycloakGroupDTO payload, String parentGroupId, String accessToken);

    KeycloakGroupDTO updateGroup(String groupId, KeycloakGroupDTO payload, String accessToken);

    void moveGroup(String groupId, String groupName, String parentGroupId, String accessToken);

    void deleteGroup(String groupId, String accessToken);

    /**
     * List groups the user currently belongs to.
     */
    List<KeycloakGroupDTO> listUserGroups(String userId, String accessToken);

    /**
     * Read memberships for a write operation. An unavailable group list must not be treated as empty.
     */
    default List<KeycloakGroupDTO> listUserGroupsStrict(String userId, String accessToken) {
        return listUserGroups(userId, accessToken);
    }

    /**
     * List members of a group (direct members).
     */
    List<KeycloakUserDTO> listGroupMembers(String groupId, int first, int max, String accessToken);

    /**
     * Add/remove user to/from a group.
     */
    void addUserToGroup(String userId, String groupId, String accessToken);
    void removeUserFromGroup(String userId, String groupId, String accessToken);

    Optional<KeycloakRoleDTO> findRealmRole(String roleName, String accessToken);

    KeycloakRoleDTO upsertRealmRole(KeycloakRoleDTO role, String accessToken);

    List<KeycloakRoleDTO> listRealmRoles(String accessToken);

    /**
     * Assign realm roles to a user using Keycloak role-mappings endpoint.
     */
    void addRealmRolesToUser(String userId, List<String> roleNames, String accessToken);

    /**
     * Remove realm roles from a user using Keycloak role-mappings endpoint.
     */
    void removeRealmRolesFromUser(String userId, List<String> roleNames, String accessToken);

    /**
     * List realm role names mapped to a user.
     */
    List<String> listUserRealmRoles(String userId, String accessToken);

    /**
     * List users who have the specified realm role.
     */
    List<KeycloakUserDTO> listUsersByRealmRole(String roleName, String accessToken);

    /**
     * Delete a realm role by name.
     */
    void deleteRealmRole(String roleName, String accessToken);

    // ---- Client roles (for dts-system) ----

    /** Resolve client UUID by its clientId. */
    java.util.Optional<String> resolveClientUuid(String clientId, String accessToken);

    /** Find a client role by name under the given clientId. */
    java.util.Optional<KeycloakRoleDTO> findClientRole(String clientId, String roleName, String accessToken);

    /** Create or update a client role under the given clientId. */
    KeycloakRoleDTO upsertClientRole(String clientId, KeycloakRoleDTO role, String accessToken);

    /** Assign client roles to a user for the given clientId. */
    void addClientRolesToUser(String userId, String clientId, java.util.List<String> roleNames, String accessToken);

    /** Remove client roles from a user for the given clientId. */
    void removeClientRolesFromUser(String userId, String clientId, java.util.List<String> roleNames, String accessToken);

    /** Read realm password policy and brute-force lockout configuration (PG-061 / PG-062). */
    default Map<String, Object> getRealmSecurityPolicy(String accessToken) {
        return Map.of();
    }

    /** Read brute-force attack-detection status for a single user. */
    default Map<String, Object> getUserLockStatus(String userId, String accessToken) {
        return Map.of("disabled", false, "numFailures", 0);
    }

    /** Clear brute-force lockout state for a single user. */
    default void unlockUser(String userId, String accessToken) {}
}
