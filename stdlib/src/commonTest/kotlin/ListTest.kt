import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.stdlib.CollectionsLibModule
import com.isycat.kotl.stdlib.CoreLibModule
import com.isycat.kotl.stdlib.IOLibModule
import com.isycat.kotl.stdlib.TextLibModule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals

class ListTest {
    @Test
    fun forEach() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val l: List<Int> = listOf(1, 2, 3, 4, 5)
            l.forEach { println(it) }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        assertEquals("1\n2\n3\n4\n5\n", console.toString())
    }

    @Test
    fun map() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            listOf(1, 2, 3, 4, 5)
                .map { it * 2 }
                .map { "(${'$'}it)" }
                .forEach { println(it) }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        assertEquals("(2)\n(4)\n(6)\n(8)\n(10)\n", console.toString())
    }

    @Test
    fun filterAndSize() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val a = listOf(1, 2, 3, 4, 5)
                .shuffled()
                .filter { it <= 3 }
                .size
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(3, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun mapIndexedAndTakeLastAndJoinToString() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val a = listOf(1, 2, 3, 4, 5)
                .mapIndexed { index, it -> "(${'$'}index: ${'$'}{ it * 2 })" }
                .takeLast(3)
                .joinToString(separator = "\n") { it -> ">${'$'}it" }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(">(2: 6)\n>(3: 8)\n>(4: 10)", (symbolTable.findPropertyByDeclaredName("a") as String))
    }

    @Test
    fun joinToString1() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            class A(val a: Int, val b: Int) {
                override fun toString(): String {
                    return "${'$'}a -> ${'$'}b"
                }
            }
            val l = listOf(A(1, 10), A(2, 5), A(3, 1))
            val s = l.joinToString("; ")
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals("1 -> 10; 2 -> 5; 3 -> 1", (symbolTable.findPropertyByDeclaredName("s") as String))
    }

    @Test
    fun joinToString2() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            class A(val a: Int, val b: Int)
            val l = listOf(A(1, 10), A(2, 5), A(3, 1))
            val s = l.joinToString("; ") { "${'$'}{it.a} -> ${'$'}{it.b}" }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals("1 -> 10; 2 -> 5; 3 -> 1", (symbolTable.findPropertyByDeclaredName("s") as String))
    }

    @Test
    fun getOperator() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val a = listOf(1, 2, 3, 4, 5)
                .map { it * 2 }
            val a0 = a[0]
            val a1 = a[1]
            val a2 = a[2]
            val a3 = a[3]
            val a4 = a[4]
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(2, (symbolTable.findPropertyByDeclaredName("a0") as Int))
        assertEquals(4, (symbolTable.findPropertyByDeclaredName("a1") as Int))
        assertEquals(6, (symbolTable.findPropertyByDeclaredName("a2") as Int))
        assertEquals(8, (symbolTable.findPropertyByDeclaredName("a3") as Int))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a4") as Int))
    }

    @Test
    fun setOperatorOnNonMutableListShouldFail() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        assertSemanticFail("""
            val a = listOf(1, 2, 3, 4, 5)
                .map { it * 2 }
            a[1] = 2
        """.trimIndent(), environment = env)
    }

    @Test
    fun setOperatorOnMutableList() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val a = mutableListOf(1, 2, 3, 4, 5)
                .map { it * 2 }
                .toMutableList()
            
            a[1] = 5
            a[2] += 10
            a[a.lastIndex] *= 3
            val a0 = a[0]
            val a1 = a[1]
            val a2 = a[2]
            val a3 = a[3]
            val a4 = a[4]
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(2, (symbolTable.findPropertyByDeclaredName("a0") as Int))
        assertEquals(5, (symbolTable.findPropertyByDeclaredName("a1") as Int))
        assertEquals(16, (symbolTable.findPropertyByDeclaredName("a2") as Int))
        assertEquals(8, (symbolTable.findPropertyByDeclaredName("a3") as Int))
        assertEquals(30, (symbolTable.findPropertyByDeclaredName("a4") as Int))
    }

    @Test
    fun addAll() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val a = mutableListOf(1, 2, 3, 4, 5)
            val b = listOf(2, 3, 9)
            
            a.addAll(b)
            
            val size = a.count()
            
            val a3 = a[3]
            val a5 = a[5]
            val a7 = a[7]
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(8, (symbolTable.findPropertyByDeclaredName("size") as Int))
        assertEquals(4, (symbolTable.findPropertyByDeclaredName("a3") as Int))
        assertEquals(2, (symbolTable.findPropertyByDeclaredName("a5") as Int))
        assertEquals(9, (symbolTable.findPropertyByDeclaredName("a7") as Int))
    }

    @Test
    @Ignore
    fun ifEmpty() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            fun f(l: List<Int>): Int {
                return l.ifEmpty { listOf(4) }
                    .fold(0) { acc, it -> acc + it }
            }
            val a = f(mutableListOf(1, 2, 3, 4, 5))
            val b = f(mutableListOf<Int>())
            val c = f(listOf<Int>())
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(15, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(4, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(4, (symbolTable.findPropertyByDeclaredName("c") as Int))
    }

    @Test
    fun onEachAndFold() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            fun f(l: List<Int>): Int {
                return l
                    .onEach { println(it) }
                    .fold(0) { acc, it -> acc + it }
            }
            val a = f(mutableListOf(1, 2, 3, 4, 5))
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(15, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals("1\n2\n3\n4\n5\n", console.toString())
    }

    @Test
    fun plusMinusOperators() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val list1 = listOf(1, 7, 4, 9)
            val list2 = listOf(2, 1, 3)
            val list3 = listOf(3, 4)
            var list = list1 + list2 - list3
            list += 5
            val a = list.size
            for (e in list) {
                println(e)
            }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(6, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals("1\n7\n9\n2\n1\n5\n", console.toString())
    }

    @Test
    fun plusAssignMinusAssignOperators() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val list1 = listOf(1, 7, 4, 9)
            val list2 = listOf(2, 1, 3)
            val list3 = listOf(3, 4)
            val list = mutableListOf<Int>()
            list += list1
            list += list2
            list -= list3
            list += 5
            list -= 1
            list -= 13579
            val a = list.size
            for (e in list) {
                println(e)
            }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(5, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals("7\n9\n2\n1\n5\n", console.toString())
    }

    @Test
    fun binarySearchElement() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val l = mutableListOf(1, 4, 6, 7, 11)
            l += 16
            val a = l.binarySearch(1)
            val b = l.binarySearch(4)
            val c = l.binarySearch(6)
            val d = l.binarySearch(7)
            val e = l.binarySearch(11)
            val f = l.binarySearch(16)
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(0, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(1, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(2, (symbolTable.findPropertyByDeclaredName("c") as Int))
        assertEquals(3, (symbolTable.findPropertyByDeclaredName("d") as Int))
        assertEquals(4, (symbolTable.findPropertyByDeclaredName("e") as Int))
        assertEquals(5, (symbolTable.findPropertyByDeclaredName("f") as Int))
    }

    @Test
    fun maxMaxByMinMinByOrNull() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            class V(val name: String, val value: Int)
            val l = listOf(V("A", 7), V("B", 29), V("C", 6), V("D", 14), V("E", 27))
            val l2 = l.map { it.value }
            val a = l2.max()
            val b = l2.min()
            val c = l.maxBy { it.value }.name
            val d = l.minByOrNull { it.value }?.name
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(29, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(6, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals("B", (symbolTable.findPropertyByDeclaredName("c") as String))
        assertEquals("C", (symbolTable.findPropertyByDeclaredName("d") as String))
    }

    @Test
    fun sorted() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val list1 = listOf(1, 7, 4, -2, 9)
            val list = list1.sorted()
            for (e in list) {
                println(e)
            }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        assertEquals("-2\n1\n4\n7\n9\n", console.toString())
    }

    @Test
    fun sort() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val list = mutableListOf(1, 7, 4)
            list += -2
            list += 9
            list.sort()
            for (e in list) {
                println(e)
            }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        assertEquals("-2\n1\n4\n7\n9\n", console.toString())
    }

    @Test
    fun sortedByCustomClass() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            class V(val name: String, val num: Int)
            val list1 = listOf(V("A", 7), V("B", 29), V("C", 6), V("D", 14), V("E", 27))
            val list = list1.sortedBy { it.num }
            for (e in list) {
                println(e.name)
            }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        assertEquals("C\nA\nD\nE\nB\n", console.toString())
    }

    @Test
    fun sortedListOfCustomClass() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            class V(val name: String, val num: Int) : Comparable<V> {
                override operator fun compareTo(other: V): Int {
                    return num.compareTo(other.num)
                }
            }
            val list1 = listOf(V("A", 7), V("B", 29), V("C", 6), V("D", 14), V("E", 27))
            val list = list1.sorted()
            for (e in list) {
                println(e.name)
            }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        assertEquals("C\nA\nD\nE\nB\n", console.toString())
    }

    @Test
    fun inOperator() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            val list = listOf("hi", "abc", "g", "def", "jk", "def")
            val a = "hi" in list
            val b = "abcd" in list
            val c = "k" !in list
            val d = "def" !in list
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(true, (symbolTable.findPropertyByDeclaredName("a") as Boolean))
        assertEquals(false, (symbolTable.findPropertyByDeclaredName("b") as Boolean))
        assertEquals(true, (symbolTable.findPropertyByDeclaredName("c") as Boolean))
        assertEquals(false, (symbolTable.findPropertyByDeclaredName("d") as Boolean))
    }

    @Test
    fun filterNotNull() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            class V(val name: String, val num: Int)
            val list1 = listOf(V("A", 7), V("B", 29), null, V("C", 6), null, null, null, V("D", 14), V("E", 27))
            val list: List<V> = list1.filterNotNull()
            for (e in list) {
                println(e.name)
            }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        assertEquals("A\nB\nC\nD\nE\n", console.toString())
    }

    @Test
    fun listOfNotNull() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            class V(val name: String, val num: Int)
            val list = listOfNotNull(8, null, null, 3, 5, null, 1, 0, 9, null)
            val size = list.size
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(6, (symbolTable.findPropertyByDeclaredName("size") as Int))
    }

    @Test
    fun mapIndexedNotNull() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            class V(val name: String, val num: Int)
            val list = listOf(V("A", 7), V("B", 29), null, V("C", 6), null, null, null, V("D", 14), V("E", 27))
                .mapIndexedNotNull { index, it ->
                    it?.let {
                        if (index % 2 != 0 && it.num > 10) {
                            it.num
                        } else null
                    }
                }
            for (e in list) {
                println(e)
            }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        assertEquals("29\n14\n", console.toString())
    }

    @Test
    fun firstNotNullOfOrNull() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            class V(val name: String, val num: Int)
            val list = listOf(V("A", 7), V("B", 29), null, V("C", 6), null, null, null, V("D", 14), V("E", 27))
            val a: String = list.firstNotNullOf { it?.let { e -> e.name.takeIf { e.num >= 10 } } }
            val b: String? = list.firstNotNullOfOrNull { it?.let { e -> e.name.takeIf { e.num >= 10 } } }
            val c: String? = list.firstNotNullOfOrNull { it?.let { e -> e.name.takeIf { e.num >= 100 } } }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals("B", (symbolTable.findPropertyByDeclaredName("a") as String))
        assertEquals("B", (symbolTable.findPropertyByDeclaredName("b") as String))
        assertEquals(null, symbolTable.findPropertyByDeclaredName("c"))
    }

    @Test
    fun first() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
            install(CollectionsLibModule())
        }
        val interpreter = interpreter("""
            class V(val name: String, val num: Int)
            val list = listOf(V("A", 7), V("B", 29), V("C", 6), V("D", 14), V("E", 27))
            fun f(s: String): String = s
            val a: String = f(list.first { it.num >= 10 }.name)
            val b: String = f(list.first { it.num >= 5 }.name)
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals("B", (symbolTable.findPropertyByDeclaredName("a") as String))
        assertEquals("A", (symbolTable.findPropertyByDeclaredName("b") as String))
    }

    @Test
    fun joinToStringFormatsUnitConsistently() {
        val unmetered = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
        }
        val metered = ExecutionEnvironment.sandboxed {
            install(CollectionsLibModule())
        }
        for (env in listOf(unmetered, metered)) {
            val interp = interpreter("fun u() {}\nval s = listOf(u()).joinToString()", executionEnvironment = env)
            interp.eval()
            assertEquals("Unit", interp.property("s"))
        }
    }
}
