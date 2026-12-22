package com.dlna.tvplayer.data

/** 判断缓存中哪些条目已失去与根目录的父子链：父目录既非根目录也不是可达容器。 */
object MediaOrphanPolicy {

    /**
     * 从根目录（父 id 为 "0"）出发按容器逐层向下，凡是走不到的条目都视为失效残留。
     * 仅容器可作为父节点向下展开：父 id 被复用成普通影片时，其下条目同样失效。
     */
    fun orphanObjectIds(entries: List<StoredMedia>): Set<String> =
        orphanObjectIdsFromNodes(entries.map { MediaNode(it.objectId, it.parentId, it.isContainer) })

    /** 与 [orphanObjectIds] 语义一致，只依赖判断所需的最小字段，适合整表扫描时避免构造完整媒体对象。 */
    fun orphanObjectIdsFromNodes(nodes: List<MediaNode>): Set<String> {
        val byParent = nodes.groupBy { it.parentId }
        val reachable = mutableSetOf<String>()
        val containers = ArrayDeque<String>()

        byParent[ROOT_PARENT_ID].orEmpty().forEach { child ->
            reachable += child.objectId
            if (child.isContainer) containers += child.objectId
        }
        while (containers.isNotEmpty()) {
            val parent = containers.removeFirst()
            byParent[parent].orEmpty().forEach { child ->
                if (reachable.add(child.objectId) && child.isContainer) {
                    containers += child.objectId
                }
            }
        }
        return nodes.filter { it.objectId !in reachable }.mapTo(HashSet()) { it.objectId }
    }

    data class MediaNode(val objectId: String, val parentId: String, val isContainer: Boolean)

    const val ROOT_PARENT_ID = "0"
}
