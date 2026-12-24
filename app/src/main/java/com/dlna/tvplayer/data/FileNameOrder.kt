package com.dlna.tvplayer.data

/**
 * 文件名自然排序：连续数字按数值比较，其余字符忽略大小写比较。
 * 用于剧集按文件名升序排列，避免“第10集”排在“第2集”之前，兼容字母数字混合的季集编号。
 */
object FileNameOrder {

    fun <T> comparatorOf(key: (T) -> String): Comparator<T> =
        Comparator { left, right -> compare(key(left), key(right)) }

    fun compare(a: String, b: String): Int {
        if (a == b) return 0
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val digitA = a[i] in '0'..'9'
            val digitB = b[j] in '0'..'9'
            if (digitA && digitB) {
                var endA = i
                while (endA < a.length && a[endA] in '0'..'9') endA++
                var endB = j
                while (endB < b.length && b[endB] in '0'..'9') endB++
                var startA = i
                while (startA < endA - 1 && a[startA] == '0') startA++
                var startB = j
                while (startB < endB - 1 && b[startB] == '0') startB++
                val lengthA = endA - startA
                val lengthB = endB - startB
                if (lengthA != lengthB) return lengthA.compareTo(lengthB)
                for (k in 0 until lengthA) {
                    val diff = a[startA + k].compareTo(b[startB + k])
                    if (diff != 0) return diff
                }
                i = endA
                j = endB
                continue
            }
            val charA = a[i].lowercaseChar()
            val charB = b[j].lowercaseChar()
            if (charA != charB) return charA.compareTo(charB)
            i++
            j++
        }
        if (i < a.length) return 1
        if (j < b.length) return -1
        // 忽略大小写与数字前导零后相同，按原始字符串兜底保证顺序稳定。
        return a.compareTo(b)
    }
}
