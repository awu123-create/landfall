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

function createMulberry32(seed: number): () => number {
  let state = seed >>> 0;
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = Math.imul(state ^ (state >>> 15), 1 | state);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function collectSubtreeIds(target: PermissionTreeNodeResp): string[] {
  const ids = [target.permissionId];
  for (const child of target.children ?? []) {
    ids.push(...collectSubtreeIds(child));
  }
  return ids;
}

function buildRandomForest(rng: () => number, maxNodes: number): PermissionTreeNodeResp[] {
  let nextId = 1;
  function buildChildren(depth: number): PermissionTreeNodeResp[] {
    if (depth >= 4 || nextId > maxNodes) {
      return [];
    }
    const count = depth === 0 ? 1 + Math.floor(rng() * 3) : Math.floor(rng() * 4);
    const items: PermissionTreeNodeResp[] = [];
    for (let i = 0; i < count && nextId <= maxNodes; i += 1) {
      const id = `perm-${String(nextId).padStart(3, "0")}`;
      nextId += 1;
      items.push({
        permissionId: id,
        code: `code:${id}`,
        name: id,
        sortOrder: i,
        children: rng() < 0.65 ? buildChildren(depth + 1) : [],
      });
    }
    return items;
  }
  return buildChildren(0);
}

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

  it("在确定性随机多根树与随机勾选序列下始终满足祖先/子树级联与全选半选不变量", () => {
    const rng = createMulberry32(0x5eed72ee);

    for (let treeIdx = 0; treeIdx < 120; treeIdx += 1) {
      const forest = buildRandomForest(rng, 24);
      const rows = flattenPermissionTree(forest);
      expect(rows.length).toBeGreaterThan(0);

      let selected = new Set<string>();
      for (let step = 0; step < 35; step += 1) {
        const row = rows[Math.floor(rng() * rows.length)];
        if (!row) {
          continue;
        }
        const nextChecked = rng() < 0.55;
        const updated = setPermissionChecked(selected, row, nextChecked);
        const subtreeIds = collectSubtreeIds(row.node);

        // 1. 幂等性：重复执行同一操作集合不变
        expect(serializePermissionIds(setPermissionChecked(updated, row, nextChecked))).toEqual(
          serializePermissionIds(updated),
        );

        if (nextChecked) {
          // 2. 勾选任意节点后，其整棵子树与全部祖先均处于已选集合
          for (const id of subtreeIds) {
            expect(updated.has(id)).toBe(true);
          }
          for (const ancestorId of row.parentIds) {
            expect(updated.has(ancestorId)).toBe(true);
          }
        } else {
          // 3. 取消勾选任意节点后，其整棵子树均不在已选集合
          for (const id of subtreeIds) {
            expect(updated.has(id)).toBe(false);
          }
        }

        // 4. 全树每个节点的 checked / indeterminate 判定与朴素定义严格等价且互斥
        for (const candidate of rows) {
          const candidateSubtree = collectSubtreeIds(candidate.node);
          const allSelected = candidateSubtree.every((id) => updated.has(id));
          const anySelected = candidateSubtree.some((id) => updated.has(id));

          const checked = isPermissionChecked(updated, candidate.node);
          const indeterminate = isPermissionIndeterminate(updated, candidate.node);

          expect(checked).toBe(allSelected);
          expect(indeterminate).toBe(!allSelected && anySelected);
          expect(checked && indeterminate).toBe(false);
        }

        selected = updated;
      }
    }
  });
});
