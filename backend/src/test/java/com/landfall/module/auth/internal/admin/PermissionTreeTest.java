package com.landfall.module.auth.internal.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.module.auth.internal.account.AccountPermission;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PermissionTreeTest {

    private static final UUID ID_1 = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID ID_2 = UUID.fromString("00000000-0000-7000-8000-000000000002");
    private static final UUID ID_3 = UUID.fromString("00000000-0000-7000-8000-000000000003");

    @Test
    void buildPermissionTree_emptyInput_returnsEmptyList() {
        assertTrue(AdminRbacService.buildPermissionTree(List.of()).isEmpty());
    }

    @Test
    void buildPermissionTree_multipleRoots_keepSortOrderThenIdOrder() {
        List<PermissionTreeNodeResp> tree = AdminRbacService.buildPermissionTree(List.of(
                perm(ID_3, null, "root-z", 20), perm(ID_1, null, "root-a", 20), perm(ID_2, null, "root-first", 10)));

        assertEquals(List.of("root-first", "root-a", "root-z"), codes(tree));
        tree.forEach(root -> assertTrue(root.children().isEmpty()));
    }

    @Test
    void buildPermissionTree_unorderedThreeLevelInput_nestsCorrectlyAndSortsSiblings() {
        UUID branchId = UUID.fromString("00000000-0000-7000-8000-00000000000a");
        List<PermissionTreeNodeResp> roots = AdminRbacService.buildPermissionTree(List.of(
                perm(UUID.fromString("00000000-0000-7000-8000-00000000000c"), branchId, "sib-d", 20),
                perm(UUID.fromString("00000000-0000-7000-8000-00000000000b"), branchId, "sib-c", 20),
                perm(UUID.fromString("00000000-0000-7000-8000-00000000000d"), branchId, "sib-a", 5),
                perm(branchId, ID_1, "branch", 30),
                perm(ID_1, null, "root", 10)));

        PermissionTreeNodeResp root = roots.getFirst();
        assertEquals("root", root.code());
        PermissionTreeNodeResp branch = root.children().getFirst();
        assertEquals("branch", branch.code());
        assertEquals(List.of("sib-a", "sib-c", "sib-d"), codes(branch.children()));
        branch.children().forEach(leaf -> assertTrue(leaf.children().isEmpty()));
    }

    @Test
    void buildPermissionTree_cycleOrOrphanOrDuplicateId_throwsIllegalState() {
        List<AccountPermission> cycle =
                List.of(perm(ID_1, ID_2, "a", 10), perm(ID_2, ID_3, "b", 10), perm(ID_3, ID_1, "c", 10));
        List<AccountPermission> orphan = List.of(perm(ID_1, null, "root", 10), perm(ID_2, ID_3, "orphan", 10));
        List<AccountPermission> duplicateSelfLoop =
                List.of(perm(ID_1, null, "root", 10), perm(ID_1, ID_1, "self-loop", 20));

        assertThrows(IllegalStateException.class, () -> AdminRbacService.buildPermissionTree(cycle));
        assertThrows(IllegalStateException.class, () -> AdminRbacService.buildPermissionTree(orphan));
        assertThrows(IllegalStateException.class, () -> AdminRbacService.buildPermissionTree(duplicateSelfLoop));
    }

    private static List<String> codes(List<PermissionTreeNodeResp> nodes) {
        return nodes.stream().map(PermissionTreeNodeResp::code).toList();
    }

    private static AccountPermission perm(UUID id, UUID parentId, String code, int sortOrder) {
        return new AccountPermission(id, parentId, code, code, sortOrder, null);
    }
}
