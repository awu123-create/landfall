import type { PermissionTreeNodeResp } from "@landfall/shared";

export interface PermissionTreeRow {
  node: PermissionTreeNodeResp;
  depth: number;
  parentIds: string[];
}

/** 深度优先展开权限树，附带层级与祖先链，供扁平渲染与级联勾选使用。 */
export function flattenPermissionTree(
  nodes: readonly PermissionTreeNodeResp[],
  depth = 0,
  parentIds: readonly string[] = [],
): PermissionTreeRow[] {
  return nodes.flatMap((node) => [
    { node, depth, parentIds: [...parentIds] },
    ...flattenPermissionTree(node.children, depth + 1, [...parentIds, node.permissionId]),
  ]);
}

export function subtreeIds(node: PermissionTreeNodeResp): string[] {
  return [node.permissionId, ...node.children.flatMap((child) => subtreeIds(child))];
}

/** 勾选 = 选中整棵子树并补齐祖先链；取消 = 移除整棵子树。 */
export function setPermissionChecked(
  selected: ReadonlySet<string>,
  row: PermissionTreeRow,
  checked: boolean,
): Set<string> {
  const next = new Set(selected);
  for (const id of subtreeIds(row.node)) {
    if (checked) {
      next.add(id);
    } else {
      next.delete(id);
    }
  }
  if (checked) {
    for (const parentId of row.parentIds) {
      next.add(parentId);
    }
  }
  return next;
}

/** 全选状态：整棵子树都在已选中集合内。 */
export function isPermissionChecked(
  selected: ReadonlySet<string>,
  node: PermissionTreeNodeResp,
): boolean {
  return subtreeIds(node).every((id) => selected.has(id));
}

/** 半选状态：子树部分选中（含自身已选但子孙未选全）。 */
export function isPermissionIndeterminate(
  selected: ReadonlySet<string>,
  node: PermissionTreeNodeResp,
): boolean {
  if (node.children.length === 0) {
    return false;
  }
  const ids = subtreeIds(node);
  const checkedCount = ids.filter((id) => selected.has(id)).length;
  return checkedCount > 0 && checkedCount < ids.length;
}

/** 提交给后端前统一排序，保证请求体稳定、便于 diff 与测试断言。 */
export function serializePermissionIds(selected: ReadonlySet<string>): string[] {
  return [...selected].sort();
}
