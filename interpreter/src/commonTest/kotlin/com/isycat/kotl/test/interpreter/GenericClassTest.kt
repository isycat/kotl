package com.isycat.kotl.test.interpreter

import com.isycat.kotl.model.ClassInstance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GenericClassTest {

    @Test
    fun pairReadProperties() {
        val interpreter = interpreter("""
            class MyPair<A, B>(val first: A, val second: B) {
                fun concat(): String = "${'$'}first,${'$'}second"
            }
            val p1 = MyPair<Int, Double>(10, 2.345)
            val a: Int = p1.first
            val b: Double = p1.second
            val c: String = p1.concat()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(4, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("b") as Double)
        assertEquals("10,2.345", (symbolTable.findPropertyByDeclaredName("c") as String))
    }

    @Test
    fun pairFunctions() {
        val interpreter = interpreter("""
            class MyPair<A, B>(val first: A, val second: B) {
                fun concat(): String = "${'$'}first,${'$'}second"
                fun getFirst(): A = this.first
                fun getSecond(): B {
                    return second
                }
            }
            val p1 = MyPair<Int, Double>(10, 2.345)
            val d: Int = p1.getFirst()
            val e: Double = p1.getSecond()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(3, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("d") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("e") as Double)
    }

    @Test
    fun pairReadWriteProperties() {
        val interpreter = interpreter("""
            class MyPair<A, B>(var first: A, var second: B) {
                fun concat(): String = "${'$'}first,${'$'}second"
            }
            val p1 = MyPair<Int, Double>(10, 2.345)
            val a: Int = p1.first
            val b: Double = p1.second
            val c: String = p1.concat()
            ++p1.first
            p1.second += 5
            val d: Int = p1.first
            val e: Double = p1.second
            val f: String = p1.concat()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(7, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("b") as Double)
        assertEquals("10,2.345", (symbolTable.findPropertyByDeclaredName("c") as String))
        assertEquals(11, (symbolTable.findPropertyByDeclaredName("d") as Int))
        compareNumber(7.345, symbolTable.findPropertyByDeclaredName("e") as Double)
        assertTrue((symbolTable.findPropertyByDeclaredName("f") as String).startsWith("11,7.34"))
    }

    @Test
    fun pairReadWriteFunctions() {
        val interpreter = interpreter("""
            class MyPair<A, B>(var first: A, var second: B) {
                fun concat(): String = "${'$'}first,${'$'}second"
                fun getFirst(): A = first
                fun setFirst(value: A) {
                    first = value
                }
                fun getSecond(): B = second
                fun setSecond(value: B) {
                    second = value
                }
            }
            val p1 = MyPair<Int, Double>(10, 2.345)
            val a: Int = p1.getFirst()
            val b: Double = p1.getSecond()
            val c: String = p1.concat()
            p1.setFirst(p1.getFirst() + 1)
            p1.setSecond(p1.getSecond() + 5)
            val d: Int = p1.getFirst()
            val e: Double = p1.getSecond()
            val f: String = p1.concat()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(7, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("b") as Double)
        assertEquals("10,2.345", (symbolTable.findPropertyByDeclaredName("c") as String))
        assertEquals(11, (symbolTable.findPropertyByDeclaredName("d") as Int))
        compareNumber(7.345, symbolTable.findPropertyByDeclaredName("e") as Double)
        assertTrue((symbolTable.findPropertyByDeclaredName("f") as String).startsWith("11,7.34"))
    }

    @Test
    fun nestedPair() {
        val interpreter = interpreter("""
            class MyPair<A, B>(val first: A, val second: B) {
                fun concat(): String = "${'$'}first,${'$'}second"
                fun getFirst(): A = this.first
                fun getSecond(): B {
                    return second
                }
            }
            val p1 = MyPair<MyPair<Int, String>, Double>(MyPair<Int, String>(10, "abc"), 2.345)
            val a: Int = p1.first.first
            val b: String = p1.first.second
            val c: Double = p1.second
            val aa: Int = p1.getFirst().getFirst()
            val bb: String = p1.getFirst().second
            val bbb: String = p1.first.getSecond()
            val cc: Double = p1.getSecond()
            val s: String = p1.concat()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(9, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("b") as String))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("c") as Double)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("aa") as Int))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("bb") as String))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("bbb") as String))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("cc") as Double)
        assertEquals("MyPair(),2.345", (symbolTable.findPropertyByDeclaredName("s") as String))
    }

    @Test
    fun multipleNestedPairs() {
        val interpreter = interpreter("""
            class MyPair<A, B>(val first: A, val second: B) {
                fun concat(): String = "${'$'}first,${'$'}second"
                fun getFirst(): A = this.first
                fun getSecond(): B {
                    return second
                }
            }
            val p1 = MyPair<MyPair<Int, String>, Double>(MyPair<Int, String>(10, "abc"), 2.345)
            val p2 = MyPair<Double, MyPair<Int, String>>(3.456, MyPair<Int, String>(16, "def"))
            val a1: Int = p1.first.first
            val b1: String = p1.first.second
            val c1: Double = p1.second
            val aa1: Int = p1.getFirst().getFirst()
            val bb1: String = p1.getFirst().second
            val bbb1: String = p1.first.getSecond()
            val cc1: Double = p1.getSecond()
            val s1: String = p1.concat()
            val a2: Int = p2.second.first
            val b2: String = p2.second.second
            val c2: Double = p2.first
            val aa2: Int = p2.getSecond().getFirst()
            val bb2: String = p2.getSecond().second
            val bbb2: String = p2.second.getSecond()
            val cc2: Double = p2.getFirst()
            val s2: String = p2.concat()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(18, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)

        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a1") as Int))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("b1") as String))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("c1") as Double)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("aa1") as Int))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("bb1") as String))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("bbb1") as String))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("cc1") as Double)
        assertEquals("MyPair(),2.345", (symbolTable.findPropertyByDeclaredName("s1") as String))

        assertEquals(16, (symbolTable.findPropertyByDeclaredName("a2") as Int))
        assertEquals("def", (symbolTable.findPropertyByDeclaredName("b2") as String))
        compareNumber(3.456, symbolTable.findPropertyByDeclaredName("c2") as Double)
        assertEquals(16, (symbolTable.findPropertyByDeclaredName("aa2") as Int))
        assertEquals("def", (symbolTable.findPropertyByDeclaredName("bb2") as String))
        assertEquals("def", (symbolTable.findPropertyByDeclaredName("bbb2") as String))
        compareNumber(3.456, symbolTable.findPropertyByDeclaredName("cc2") as Double)
        assertEquals("3.456,MyPair()", (symbolTable.findPropertyByDeclaredName("s2") as String))
    }

    @Test
    fun deeplyNestedClass() {
        val interpreter = interpreter("""
            class MyPair<A, B>(val first: A, val second: B) {
                fun concat(): String = "${'$'}first,${'$'}second"
                fun getFirst(): A = this.first
                fun getSecond(): B {
                    return second
                }
            }
            class MyVal<T>(val value: T) {
                fun getValue(): T = value
            }
            val p = MyPair<MyVal<MyVal<MyVal<MyVal<MyVal<MyPair<Int, String>>>>>>, Double>(
                MyVal<MyVal<MyVal<MyVal<MyVal<MyPair<Int, String>>>>>>(
                    MyVal<MyVal<MyVal<MyVal<MyPair<Int, String>>>>>(
                        MyVal<MyVal<MyVal<MyPair<Int, String>>>>(
                            MyVal<MyVal<MyPair<Int, String>>>(
                                MyVal<MyPair<Int, String>>(
                                    MyPair<Int, String>(10, "abc")
                                )
                            )
                        )
                    )
                ),
                2.345
            )
            val a: Int = p.first.value.value.value.value.value.first
            val b: String = p.first.value.value.value.value.value.second
            val c: Double = p.second
            val aa: Int = p.getFirst().getValue().getValue().getValue().getValue().getValue().getFirst()
            val bb: String = p.getFirst().getValue().getValue().value.value.getValue().second
            val bbb: String = p.first.value.getValue().getValue().value.value.getSecond()
            val cc: Double = p.getSecond()
            val s: String = p.concat()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(9, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("b") as String))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("c") as Double)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("aa") as Int))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("bb") as String))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("bbb") as String))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("cc") as Double)
        assertEquals("MyVal(),2.345", (symbolTable.findPropertyByDeclaredName("s") as String))
    }

    @Test
    fun memberPropertiesOfTypeParametersInClassBody() {
        val interpreter = interpreter("""
            class MyPair<A, B>(first: A, second: B) {
                val first: A = first
                val second: B = second
                
                fun concat(): String = "${'$'}first,${'$'}second"
                fun getFirst(): A = this.first
                fun getSecond(): B {
                    return second
                }
            }
            val p1 = MyPair<Int, Double>(10, 2.345)
            val a: Int = p1.first
            val b: Double = p1.second
            val c: String = p1.concat()
            val d: Int = p1.getFirst()
            val e: Double = p1.getSecond()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(6, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("b") as Double)
        assertEquals("10,2.345", (symbolTable.findPropertyByDeclaredName("c") as String))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("d") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("e") as Double)
    }

    @Test
    fun memberPropertiesOfTypeParametersInInit1() {
        val interpreter = interpreter("""
            class MyPair<A, B>(first: A, second: B) {
                var first: A? = null
                var second: B? = null
                
                init {
                    this.first = first
                    this.second = second
                }
                
                fun concat(): String = "${'$'}first,${'$'}second"
                fun getFirst(): A = this.first!!
                fun getSecond(): B {
                    return second!!
                }
            }
            val p1 = MyPair<Int, Double>(10, 2.345)
            val a: Int = p1.first!!
            val b: Double = p1.second!!
            val c: String = p1.concat()
            val d: Int = p1.getFirst()
            val e: Double = p1.getSecond()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(6, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("b") as Double)
        assertEquals("10,2.345", (symbolTable.findPropertyByDeclaredName("c") as String))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("d") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("e") as Double)
    }

    @Test
    fun memberPropertiesOfTypeParametersInInit2() {
        val interpreter = interpreter("""
            class MyPair<A, B>(first: A, second: B) {
                var first: A? = null
                var second: B? = null
                
                init {
                    val a: A = first
                    val b: B = second
                    this.first = a
                    this.second = b
                }
                
                fun concat(): String = "${'$'}first,${'$'}second"
                fun getFirst(): A = this.first!!
                fun getSecond(): B {
                    return second!!
                }
            }
            val p1 = MyPair<Int, Double>(10, 2.345)
            val a: Int = p1.first!!
            val b: Double = p1.second!!
            val c: String = p1.concat()
            val d: Int = p1.getFirst()
            val e: Double = p1.getSecond()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(6, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("b") as Double)
        assertEquals("10,2.345", (symbolTable.findPropertyByDeclaredName("c") as String))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("d") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("e") as Double)
    }

    @Test
    fun classesWithSameTypeParameterName() {
        val interpreter = interpreter("""
            class MyVal1<T>(val value: T) {
                fun getValue(): T = value
            }
            class MyVal2<T>(val value: T) {
                fun getValue(): T = value
            }
            val o = MyVal1<MyVal2<Int>>(MyVal2<Int>(10))
            val a: Int = o.getValue().getValue()
            val b: Int = o.value.value
            val c: Int = o.value.getValue()
            val d: Int = o.getValue().value
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(5, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("c") as Int))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("d") as Int))
    }

    @Test
    fun lambdaReferringClassTypeParameter() {
        val interpreter = interpreter("""
            class MyVal2<T>(val value: T) {
                fun getValueReader(): () -> T = { value }
            }
            val o = MyVal2<Int>(10)
            val f: () -> Int = o.getValueReader()
            val a: Int = f()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(3, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun lambdaInferringClassTypeParameter() {
        val interpreter = interpreter("""
            class MyVal2<T>(val value: T) {
                fun getValueReader(): () -> T = { value }
            }
            val o = MyVal2<Int>(10)
            val a: Int = o.getValueReader()()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(2, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun lambdaUsesClassTypeParameter() {
        val interpreter = interpreter("""
            class MyVal2<T>(val value: T) {
                fun getValueReader(): () -> T = {
                    val x: T = value
                    x
                }
            }
            val o = MyVal2<Int>(10)
            val a: Int = o.getValueReader()()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(2, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun lambdaUsesClassTypeParameterDifferentFromReturnType() {
        val interpreter = interpreter("""
            class MyVal2<T>(val value: T) {
                fun getValueReader(): () -> Int = {
                    val x: T = value
                    x as Int
                }
            }
            val o = MyVal2<Int>(10)
            val a: Int = o.getValueReader()()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(2, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun lambdaUsesClassTypeParameterOfNonTypeParameterType() {
        val interpreter = interpreter("""
            class MyVal1<T>(val value: T) {
                fun getValue(): T = value
            }
            class MyVal2<T>(val value: T) {
                fun getValueReader(): () -> Int = {
                    val x: T = value
                    (x as MyVal1<Int>).getValue()
                }
            }
            val o = MyVal2<MyVal1<Int>>(MyVal1<Int>(10))
            val a: Int = o.getValueReader()()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(2, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun nestedLambdaUsesClassTypeParameter() {
        val interpreter = interpreter("""
            class MyVal1<T>(val value: T) {
                fun getValue(): T = value
            }
            class MyVal2<T>(val value: T) {
                fun getValueReader(): () -> (() -> Int) = {
                    {
                        val x: T = value
                        (x as MyVal1<Int>).getValue()
                    }
                }
            }
            val o = MyVal2<MyVal1<Int>>(MyVal1<Int>(10))
            val a: Int = o.getValueReader()()()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(2, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun genericClassCallAnotherGenericClass1() {
        val interpreter = interpreter("""
            class MyVal1<T>(val value: T) {
                fun getValue(): T = value
            }
            val o1 = MyVal1<String>("abc")
            class MyVal2<T>(val value: T) {
                fun getValue(): T = value
                fun func(): String = o1.getValue()
            }
            val o2 = MyVal2<Int>(10)
            val a: String = o2.func()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(3, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("a") as String))
    }

    @Test
    fun genericClassCallAnotherGenericClass2() {
        val interpreter = interpreter("""
            class MyVal1<A>(val value: A) {
                fun getValue(): A = value
            }
            val o1 = MyVal1<String>("abc")
            class MyVal2<B>(val value: B) {
                fun getValue(): B = value
                fun func(): String = o1.getValue()
            }
            val o2 = MyVal2<Int>(10)
            val a: String = o2.func()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(3, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("a") as String))
    }

    @Test
    fun castConstantToGeneric() {
        val interpreter = interpreter("""
            class MyVal1<T>(val value: T) {
                fun getValue(): T = value
                fun func(): T = "abc" as T
            }
            val o = MyVal1<String>("def")
            val a: String = o.func()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(2, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("a") as String))
    }

    @Test
    fun castExpressionToGeneric() {
        val interpreter = interpreter("""
            class MyVal1<T>(val value: T) {
                fun getValue(): T = value
                fun func(): T = ("abc" + (value as String)) as T
            }
            val o = MyVal1<String>("def")
            val a: String = o.func()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(2, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals("abcdef", (symbolTable.findPropertyByDeclaredName("a") as String))
    }

    @Test
    fun lambdaAsArgument() {
        val interpreter = interpreter("""
            class MyVal1<T>(var value: T) {
                fun getValue(): T = value
                fun func(op: () -> T): T = op()
            }
            val o = MyVal1<Int>(10)
            val a = o.func { 15 }
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(2, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(15, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun constructOtherClassOfSameTypeParameter() {
        val interpreter = interpreter("""
            class MyVal1<T>(var value: T) {
                fun getValue(): T = value
                fun func(op: () -> T): T = op()
            }
            class MyVal2<T>(var value: T) {
                fun produce(): MyVal1<T> = MyVal1<T>(value)
            }
            val o2 = MyVal2<Int>(10)
            val o1 = o2.produce()
            val a = o1.getValue()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(3, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals("MyVal2", (symbolTable.findPropertyByDeclaredName("o2") as ClassInstance).clazz!!.fullQualifiedName)
        assertEquals("Int", (symbolTable.findPropertyByDeclaredName("o2") as ClassInstance).typeArgumentByName["T"]!!.descriptiveName)
        assertEquals("MyVal1", (symbolTable.findPropertyByDeclaredName("o1") as ClassInstance).clazz!!.fullQualifiedName)
        assertEquals("Int", (symbolTable.findPropertyByDeclaredName("o1") as ClassInstance).typeArgumentByName["T"]!!.descriptiveName)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun otherClassNameIsSameAsTypeParameterName() {
        val interpreter = interpreter("""
            class T {
                fun f(): Int = 5
            }
            class MyVal1<T>(var value: T) {
                fun getValue(): T = value
                fun func(op: () -> T): T = op()
                fun asT(): T = 20 as T
            }
            val o = MyVal1<Int>(10)
            val a = o.func { 15 }
            val b = o.value
            val c = o.getValue()
            val d = o.asT()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(5, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(15, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("c") as Int))
        assertEquals(20, (symbolTable.findPropertyByDeclaredName("d") as Int))
    }

    @Test
    fun classNameIsSameAsTypeParameterName() {
        val interpreter = interpreter("""
            class T<T>(var value: T) {
                fun getValue(): T = value
                fun func(op: () -> T): T = op()
                fun asT(): T = 20 as T
            }
            val o = T<Int>(10)
            val a = o.func { 15 }
            val b = o.value
            val c = o.getValue()
            val d = o.asT()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(5, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(15, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("c") as Int))
        assertEquals(20, (symbolTable.findPropertyByDeclaredName("d") as Int))
    }

    @Test
    fun classNameIsSameAsTypeParameterNameNested() {
        val interpreter = interpreter("""
            class T<T>(var value: T) {
                fun getValue(): T = value
                fun func(op: () -> T): T = op()
                fun asT(): T = 20 as T
            }
            val o = T<T<T<Int>>>(T<T<Int>>(T<Int>(10)))
            val a = o.getValue().value.func { 15 }
            val b = o.value.value.value
            val c = o.getValue().getValue().getValue()
            val d = o.value.getValue().asT()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(5, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(15, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("c") as Int))
        assertEquals(20, (symbolTable.findPropertyByDeclaredName("d") as Int))
    }

    @Test
    fun overrideMemberFunction() {
        val interpreter = interpreter("""
            open class A<T>(var value: T) {
                open fun getValue(): T = value
                open fun setValue(v: T) {
                    value = v
                }
            }
            class B(value: Int) : A<Int>(value) {
                override fun getValue(): Int = 3 * value
                override fun setValue(v: Int) {
                    value = 2 * v
                }
            }
            val o = B(15)
            val a = o.getValue()
            o.setValue(47)
            val b = o.getValue()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(3, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(45, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(282, (symbolTable.findPropertyByDeclaredName("b") as Int))
    }

    @Test
    fun memberPropertiesOfTypeParametersInInitOfDeeplyInheritedClass() {
        val interpreter = interpreter("""
            open class MyPair<A, B>(first: A, second: B) {
                var first: A? = null
                var second: B? = null
                
                init {
                    val a: A = first
                    val b: B = second
                    this.first = a
                    this.second = b
                }
                
                fun concat(): String = "${'$'}first,${'$'}second"
                fun getFirst(): A = this.first!!
                fun getSecond(): B {
                    return second!!
                }
            }
            open class MyPair2<A, B>(first: A, second: B) : MyPair<A, B>(first, second)
            open class MyPair3<C, D>(first: C, second: D) : MyPair2<C, D>(first, second)
            open class MyPair4<A, B>(first: A, second: B) : MyPair3<A, B>(first, second)
            class MyPair5<E, F>(first: E, second: F) : MyPair4<E, F>(first, second)
            val p1 = MyPair5<Int, Double>(10, 2.345)
            val a: Int = p1.first!!
            val b: Double = p1.second!!
            val c: String = p1.concat()
            val d: Int = p1.getFirst()
            val e: Double = p1.getSecond()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(6, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("b") as Double)
        assertEquals("10,2.345", (symbolTable.findPropertyByDeclaredName("c") as String))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("d") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("e") as Double)
    }

    @Test
    fun memberFunctionsOfDeeplyInheritedGenericClass() {
        val interpreter = interpreter("""
            open class MyPair<A, B>(first: A, second: B) {
                var first: A? = null
                var second: B? = null
                
                init {
                    val a: A = first
                    val b: B = second
                    this.first = a
                    this.second = b
                }
                
                fun concat(): String = "${'$'}first,${'$'}second"
                fun setFirst(value: A) {
                    first = value
                }
                fun getFirst(): A = this.first!!
                fun setSecond(value: B) {
                    this.second = value
                }
                fun getSecond(): B {
                    return second!!
                }
            }
            open class MyPair2<A, B>(first: A, second: B) : MyPair<A, B>(first, second)
            open class MyPair3<C, D>(first: C, second: D) : MyPair2<C, D>(first, second)
            open class MyPair4<A, B>(first: A, second: B) : MyPair3<A, B>(first, second)
            class MyPair5<E, F>(first: E, second: F) : MyPair4<E, F>(first, second)
            val p1 = MyPair5<Int, Double>(10, 2.345)
            val a: Int = p1.first!!
            val b: Double = p1.second!!
            val c: String = p1.concat()
            val d: Int = p1.getFirst()
            val e: Double = p1.getSecond()
            p1.setFirst(p1.getFirst() + 6)
            p1.setSecond(p1.getSecond() + 8)
            val f: Int = p1.getFirst()
            val g: Double = p1.getSecond()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(8, symbolTable.propertyValues.size)
        println(symbolTable.propertyValues)
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("a") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("b") as Double)
        assertEquals("10,2.345", (symbolTable.findPropertyByDeclaredName("c") as String))
        assertEquals(10, (symbolTable.findPropertyByDeclaredName("d") as Int))
        compareNumber(2.345, symbolTable.findPropertyByDeclaredName("e") as Double)
        assertEquals(16, (symbolTable.findPropertyByDeclaredName("f") as Int))
        compareNumber(10.345, symbolTable.findPropertyByDeclaredName("g") as Double)
    }
}
