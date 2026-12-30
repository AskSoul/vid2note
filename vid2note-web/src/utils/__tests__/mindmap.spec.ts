import { describe, expect, it } from 'vitest'
import {
  MAP_ERROR_ROOT_TITLE,
  LARGE_TREE_NODE_THRESHOLD,
  adaptMindmapTree,
  buildMapErrorTree,
  countMapNodes,
  firstAnchorT,
  initialExpandLevelFor,
  mapNodeHtml,
} from '@/utils/mindmap'
import type { MapNode } from '@/api/types'

function chain(n: number): MapNode {
  let node: MapNode = { content: 'leaf' }
  for (let i = 0; i < n; i++) node = { content: `n${i}`, children: [node] }
  return node
}

function wide(n: number): MapNode {
  return { content: 'root', children: Array.from({ length: n }, (_, i) => ({ content: `c${i}` })) }
}

describe('mindmap utils', () => {
  it('counts nodes including root', () => {
    expect(countMapNodes(null)).toBe(0)
    expect(countMapNodes({ content: 'r' })).toBe(1)
    expect(countMapNodes({ content: 'r', children: [{ content: 'a', children: [{ content: 'b' }] }, { content: 'c' }] })).toBe(4)
  })

  it('folds large trees to skeleton and expands small trees', () => {
    expect(LARGE_TREE_NODE_THRESHOLD).toBe(120)
    expect(initialExpandLevelFor(wide(100))).toBe(-1)
    // wide(n) 含根共 n+1 个节点：总数=阈值不折叠，超过才折叠
    expect(initialExpandLevelFor(wide(LARGE_TREE_NODE_THRESHOLD - 1))).toBe(-1)
    expect(initialExpandLevelFor(wide(LARGE_TREE_NODE_THRESHOLD))).toBe(2)
    expect(initialExpandLevelFor(wide(300))).toBe(2)
  })

  it('builds failure reason tree with escaped reason', () => {
    const tree = buildMapErrorTree('<script>alert(1)</script> 超时')
    expect(tree.content).toBe(MAP_ERROR_ROOT_TITLE)
    expect(tree.children?.[0].content).toContain('&lt;script&gt;')
    expect(tree.children?.[0].content).not.toContain('<script>')
    expect(buildMapErrorTree('').children?.[0].content).toContain('未知错误')
    expect(tree.children?.[1].content).toContain('重构')
    expect(tree.children?.[1].content).not.toContain('继续')
  })

  it('wraps node text with hidden data-t anchor only when t is valid (no time capsule)', () => {
    expect(mapNodeHtml('要点', null)).toBe('要点')
    expect(mapNodeHtml('要点', undefined)).toBe('要点')
    expect(mapNodeHtml('要点', Number.NaN)).toBe('要点')
    expect(mapNodeHtml('要点', -1)).toBe('要点')
    const html = mapNodeHtml('要点', 754)
    expect(html).toContain('class="mm-node-hit"')
    expect(html).toContain('data-t="754"')
    expect(html).toContain('要点')
    expect(html).not.toContain('mm-ts')
    expect(html).not.toContain('12:34')
  })

  it('firstAnchorT falls back from parent to first descendant anchor', () => {
    const tree: MapNode = {
      content: 'root',
      children: [
        { content: 'no-anchor', children: [{ content: 'deep', t: 42 }] },
        { content: 'later', t: 100 },
      ],
    }
    expect(firstAnchorT(tree)).toBe(42)
    expect(firstAnchorT({ content: 'leaf' })).toBeNull()
    expect(firstAnchorT({ content: 'self', t: 5, children: [{ content: 'child', t: 1 }] })).toBe(5)
  })

  it('chain counting sanity', () => {
    expect(countMapNodes(chain(5))).toBe(6)
  })
})

describe('adaptMindmapTree ancestor anchors', () => {
  it('inherits ancestor anchor for unanchored leaves', () => {
    const tree: MapNode = {
      content: 'root',
      children: [
        { content: 'branch', t: 10, children: [{ content: 'leaf-no-t' }] },
        {
          content: 'parent-no-t',
          children: [{ content: 'child-own', t: 42 }, { content: 'child-leaf' }],
        },
      ],
    }
    const adapted = adaptMindmapTree(tree)
    // root 无自身 t：回退第一个有效子孙锚点 10，并作为后代兜底
    expect(adapted.content).toContain('data-t="10"')
    expect(adapted.children[0].content).toContain('data-t="10"')
    expect(adapted.children[0].children[0].content).toContain('data-t="10"')
    // 父节点无自身 t：取第一个子节点有效锚点 42；无锚点子叶继承 42
    expect(adapted.children[1].content).toContain('data-t="42"')
    expect(adapted.children[1].children[0].content).toContain('data-t="42"')
    expect(adapted.children[1].children[1].content).toContain('data-t="42"')
  })

  it('keeps own anchor priority and inherits across levels', () => {
    const tree: MapNode = {
      content: 'root',
      t: 5,
      children: [
        { content: 'mid', children: [{ content: 'deep' }] },
        { content: 'override', t: 99 },
      ],
    }
    const adapted = adaptMindmapTree(tree)
    expect(adapted.content).toContain('data-t="5"')
    expect(adapted.children[0].content).toContain('data-t="5"')
    expect(adapted.children[0].children[0].content).toContain('data-t="5"')
    expect(adapted.children[1].content).toContain('data-t="99"')
  })

  it('leaves a wholly unanchored tree unclickable', () => {
    const adapted = adaptMindmapTree({
      content: 'root',
      children: [{ content: 'a', children: [{ content: 'b' }] }],
    })
    expect(JSON.stringify(adapted)).not.toContain('data-t')
    expect(adapted.children[0].children[0].children).toEqual([])
  })
})
