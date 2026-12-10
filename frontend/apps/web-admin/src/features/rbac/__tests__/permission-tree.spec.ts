import type { PermissionTreeNodeResp } from "@landfall/shared";
import { describe, expect, it } from "vitest";
import {
  flattenPermissionTree,
  isPermissionChecked,
  isPermissionIndeterminate,
  serializePermissionIds,
  setPermissionChecked,
} from "../permission-tree";

function node(
  code: string,
  children: PermissionTreeNodeResp[] = [],
  permissionId = `id-${code}`,
): PermissionTreeNodeResp {
  return { permissionId, code, name: code, sortOrder: 0, children };
}

const TREE: PermissionTreeNodeResp[] = [
  node("admin:access", [
    node("admin:user:manage"),
    node("admin:role:manage", [node("admin:permission:sub")]),
  ]),
];

describe("flattenPermissionTree", () => {
  it("按深度优先展开并记录祖先链", () => {
    const rows = flattenPermissionTree(TREE);

    expect(rows.map((row) => row.node.code)).toEqual([
      "admin:access",
      "admin:user:manage",
      "admin:role:manage",
      "admin:permission:sub",
    ]);
    expect(rows.map((row) => row.depth)).toEqual([0, 1, 1, 2]);
    expect(rows[3]?.parentIds).toEqual(["id-admin:access", "id-admin:role:manage"]);
  });
});

describe("setPermissionChecked", () => {
  it("勾选父节点会级联选中整棵子树", () => {
    const rows = flattenPermissionTree(TREE);
    const root = rows[0];
    if (!root) {
      throw new Error("fixture 缺少根节点");
    }

    const selected = setPermissionChecked(new Set(), root, true);

    expect([...selected].sort()).toEqual([
      "id-admin:access",
      "id-admin:permission:sub",
      "id-admin:role:manage",
      "id-admin:user:manage",
    ]);
  });

  it("勾选子节点会补齐祖先链", () => {
    const rows = flattenPermissionTree(TREE);
    const leaf = rows[3];
    if (!leaf) {
      throw new Error("fixture 缺少叶子节点");
    }

    const selected = setPermissionChecked(new Set(), leaf, true);

    expect([...selected].sort()).toEqual([
      "id-admin:access",
      "id-admin:permission:sub",
      "id-admin:role:manage",
    ]);
  });

  it("取消父节点会移除整棵子树", () => {
    const rows = flattenPermissionTree(TREE);
    const root = rows[0];
    if (!root) {
      throw new Error("fixture 缺少根节点");
    }
    const all = setPermissionChecked(new Set(), root, true);

    const cleared = setPermissionChecked(all, root, false);

    expect(cleared.size).toBe(0);
  });
});

describe("permission selection state", () => {
  it("识别全选与半选状态", () => {
    const rows = flattenPermissionTree(TREE);
    const roleNode = rows[2]?.node;
    if (!roleNode) {
      throw new Error("fixture 缺少中间节点");
    }
    const partiallySelected = new Set(["id-admin:access", "id-admin:role:manage"]);

    expect(isPermissionChecked(partiallySelected, roleNode)).toBe(false);
    expect(isPermissionIndeterminate(partiallySelected, roleNode)).toBe(true);
    expect(isPermissionIndeterminate(new Set(), roleNode)).toBe(false);
  });

  it("序列化结果按字典序稳定输出", () => {
    expect(serializePermissionIds(new Set(["b", "a", "c"]))).toEqual(["a", "b", "c"]);
  });
});
