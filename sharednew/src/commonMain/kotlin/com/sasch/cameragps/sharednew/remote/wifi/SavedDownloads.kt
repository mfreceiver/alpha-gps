package com.sasch.cameragps.sharednew.remote.wifi

/** An immutable AVL set: updates copy only the search path, never an already published snapshot. */
internal class SavedDownloads private constructor(private val root: Node?, override val size: Int) :
    AbstractSet<WifiPhotoDownload>() {
    private data class Node(
        val value: WifiPhotoDownload, val left: Node? = null, val right: Node? = null,
        val height: Int = maxOf(left.height, right.height) + 1,
    )

    override fun contains(element: WifiPhotoDownload): Boolean {
        var node = root
        while (node != null) {
            val order = compare(element, node.value)
            if (order == 0) return true
            node = if (order < 0) node.left else node.right
        }
        return false
    }

    override fun iterator(): Iterator<WifiPhotoDownload> = sequence {
        val stack = mutableListOf<Node>()
        var node = root
        while (node != null || stack.isNotEmpty()) {
            while (node != null) {
                stack.add(node)
                node = node.left
            }
            val current = stack.removeAt(stack.lastIndex)
            yield(current.value)
            node = current.right
        }
    }.iterator()

    fun add(value: WifiPhotoDownload): SavedDownloads {
        if (contains(value)) return this
        return SavedDownloads(insert(root, value), size + 1)
    }

    fun remove(value: WifiPhotoDownload): SavedDownloads {
        if (!contains(value)) return this
        return SavedDownloads(delete(root!!, value), size - 1)
    }

    companion object {
        private val Node?.height: Int get() = this?.height ?: 0
        private fun compare(a: WifiPhotoDownload, b: WifiPhotoDownload): Int =
            a.handle.compareTo(b.handle).let { if (it != 0) it else a.format.ordinal.compareTo(b.format.ordinal) }

        private fun insert(node: Node?, value: WifiPhotoDownload): Node {
            if (node == null) return Node(value)
            val n = if (compare(value, node.value) < 0) Node(node.value, insert(node.left, value), node.right)
                else Node(node.value, node.left, insert(node.right, value))
            return rebalance(n)
        }

        private fun delete(node: Node, value: WifiPhotoDownload): Node? {
            val order = compare(value, node.value)
            if (order < 0) return rebalance(Node(node.value, delete(node.left!!, value), node.right))
            if (order > 0) return rebalance(Node(node.value, node.left, delete(node.right!!, value)))
            if (node.left == null) return node.right
            if (node.right == null) return node.left
            var successor = node.right
            while (successor!!.left != null) successor = successor.left
            return rebalance(Node(successor.value, node.left, delete(node.right, successor.value)))
        }

        private fun rebalance(n: Node): Node {
            val balance = n.left.height - n.right.height
            if (balance > 1) {
                val left = n.left!!
                return rotateRight(if (left.left.height < left.right.height) Node(n.value, rotateLeft(left), n.right) else n)
            }
            if (balance < -1) {
                val right = n.right!!
                return rotateLeft(if (right.right.height < right.left.height) Node(n.value, n.left, rotateRight(right)) else n)
            }
            return n
        }
        private fun rotateRight(n: Node): Node {
            val left = n.left!!
            return Node(left.value, left.left, Node(n.value, left.right, n.right))
        }
        private fun rotateLeft(n: Node): Node {
            val right = n.right!!
            return Node(right.value, Node(n.value, n.left, right.left), right.right)
        }
        internal val empty = SavedDownloads(null, 0)
    }
}

internal fun Set<WifiPhotoDownload>.withSavedDownload(value: WifiPhotoDownload): Set<WifiPhotoDownload> {
    val persistent = this as? SavedDownloads ?: fold(SavedDownloads.empty) { set, item -> set.add(item) }
    return persistent.add(value)
}

internal fun Set<WifiPhotoDownload>.withoutSavedDownload(value: WifiPhotoDownload): Set<WifiPhotoDownload> {
    if (value !in this) return this
    val persistent = this as? SavedDownloads ?: fold(SavedDownloads.empty) { set, item -> set.add(item) }
    return persistent.remove(value)
}
