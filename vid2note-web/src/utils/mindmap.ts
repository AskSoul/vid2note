import type { MapNode } from '@/api/types'
import { t as tr } from '@/i18n'

/** 大树阈值：超过该节点数时导图默认折叠到「根 + 主分支」骨架（小树仍全展开） */
export const LARGE_TREE_NODE_THRESHOLD = 120

/** 统计导图节点数（含根节点；空树 0） */
export function countMapNodes(tree: MapNode | null | undefined): number {
  if (!tree) return 0
  let count = 1
  for (const child of tree.children ?? []) count += countMapNodes(child)
  return count
}

/**
 * markmap initialExpandLevel：-1=全展开；根 depth=1，depth >= level 的节点折叠其子节点。
 * 大树返回 2（根 + 主分支可见，点节点展开下级），小树返回 -1。
 */
export function initialExpandLevelFor(tree: MapNode | null | undefined): number {
  return countMapNodes(tree) > LARGE_TREE_NODE_THRESHOLD ? 2 : -1
}

/** 简单 HTML 转义（错误原因等纯文本进入 markmap foreignObject 前必须转义） */
export function escapeMapHtml(text: string): string {
  return text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}

export const MAP_ERROR_ROOT_TITLE = '导图生成失败'

/** LLM 导图失败时的占位导图树（根=导图生成失败，子节点=失败原因与重试提示） */
export function buildMapErrorTree(reason: string | null | undefined): MapNode {
  const msg = (reason ?? '').trim() || tr('ui.6e46b72d')
  return {
    content: tr('ui.c4c54d38'),
    children: [
      { content: tr('ui.828e2961', [escapeMapHtml(msg)]) },
      { content: tr('ui.f4fff61b') },
    ],
  }
}

/** 节点自身或第一个有效子孙锚点（#107：父节点无自身锚点时回退第一个子节点有效锚点；无锚点返回 null） */
export function firstAnchorT(node: MapNode | null | undefined): number | null {
  if (!node) return null
  if (typeof node.t === 'number' && Number.isFinite(node.t) && node.t >= 0) return Math.round(node.t)
  for (const child of node.children ?? []) {
    const t = firstAnchorT(child)
    if (t != null) return t
  }
  return null
}

/** 节点文案 HTML：有有效时间锚点时用带 data-t 的隐藏锚点包装（界面不显示时间胶囊，点击节点文字跳转）；无锚点原样返回 */
export function mapNodeHtml(content: string, t?: number | null): string {
  if (t == null || !Number.isFinite(t) || t < 0) return content
  return `<span class="mm-node-hit" data-t="${Math.round(t)}" style="cursor:pointer;border-radius:3px;transition:background 0.12s">${content}</span>`
}

export interface MindmapRenderNode {
  content: string
  children: MindmapRenderNode[]
}

/**
 * 渲染树适配（#110）：祖先锚点继承——节点有效锚点 = 自身/第一个有效子孙锚点（firstAnchorT）?? 父/祖先传入锚点；
 * 自身 t 优先、父节点无自身锚点时回退第一个子节点有效锚点；整树完全无锚点时所有节点原样无 data-t（不可点）。
 */
export function adaptMindmapTree(tree: MapNode, inheritedAnchor: number | null = null): MindmapRenderNode {
  const anchor = firstAnchorT(tree) ?? inheritedAnchor
  return {
    content: mapNodeHtml(tree.content, anchor),
    children: (tree.children ?? []).map((child) => adaptMindmapTree(child, anchor)),
  }
}
