package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan

/**
 * Typed, immutable, CFG/block-based Intermediate Representation for the Kotl Phase 5 native
 * compilation prototype.
 *
 * Every nested expression is flattened into sequenced [IrStmt.EvalTemp] bindings over atomic
 * [IrAtom] operands so C argument evaluation order can never alter Kotlin semantics.
 */
sealed interface IrType {
    val displayName: String

    data object I32 : IrType {
        override val displayName: String = "Int"
    }

    data object I64 : IrType {
        override val displayName: String = "Long"
    }

    data object U32 : IrType {
        override val displayName: String = "UInt"
    }

    data object U64 : IrType {
        override val displayName: String = "ULong"
    }

    data object BOOL : IrType {
        override val displayName: String = "Boolean"
    }

    data object UNIT : IrType {
        override val displayName: String = "Unit"
    }

    data object VOID : IrType {
        override val displayName: String = "Nothing"
    }

    /**
     * Fixed-capacity `IntArray` (when [fixedLength] != null at an allocation site) or a borrowed
     * `(int32_t *data, int32_t len)` slice view (when [fixedLength] == null, e.g. parameter).
     */
    data class IntArray(val fixedLength: Int? = null) : IrType {
        override val displayName: String =
            if (fixedLength != null) "IntArray[$fixedLength]" else "IntArray"
    }

    fun isSignedInt(): Boolean = this === I32 || this === I64
    fun isUnsignedInt(): Boolean = this === U32 || this === U64
    fun isInteger(): Boolean = isSignedInt() || isUnsignedInt()
    fun isScalarValue(): Boolean = isInteger() || this === BOOL

    fun isAssignableTo(target: IrType): Boolean {
        if (this == target) return true
        if (this is IntArray && target is IntArray) {
            return target.fixedLength == null || this.fixedLength == target.fixedLength
        }
        return false
    }
}

enum class IrBinaryOp {
    ADD,
    SUB,
    MUL,
    DIV,
    REM,
    EQ,
    NE,
    LT,
    LE,
    GT,
    GE,
    SHL,
    SHR,
    USHR,
    BIT_AND,
    BIT_OR,
    BIT_XOR,
}

enum class IrUnaryOp {
    NEG,
    NOT,
    BIT_INV,
}

enum class IrFaultKind(val wireCode: Int) {
    DIV_BY_ZERO(1),
    INDEX_OUT_OF_BOUNDS(2),
    UNREACHABLE(3),
}

/**
 * Atomic, side-effect-free value reference used as operands of flat [IrExpr] and [IrStmt] nodes.
 */
sealed interface IrAtom {
    val type: IrType

    data class ConstI32(val value: Int) : IrAtom {
        override val type: IrType = IrType.I32
    }

    data class ConstI64(val value: Long) : IrAtom {
        override val type: IrType = IrType.I64
    }

    data class ConstU32(val value: UInt) : IrAtom {
        override val type: IrType = IrType.U32
    }

    data class ConstU64(val value: ULong) : IrAtom {
        override val type: IrType = IrType.U64
    }

    data class ConstBool(val value: Boolean) : IrAtom {
        override val type: IrType = IrType.BOOL
    }

    data object ConstUnit : IrAtom {
        override val type: IrType = IrType.UNIT
    }

    data class TempRef(val tempId: Int, override val type: IrType) : IrAtom
    data class ParamRef(val paramIndex: Int, val name: String, override val type: IrType) : IrAtom
    data class LocalRef(val localId: Int, val name: String, override val type: IrType) : IrAtom
    data class GlobalRef(val globalId: String, override val type: IrType) : IrAtom
}

/**
 * Flat single-step expression whose operands are strictly [IrAtom] values.
 */
sealed interface IrExpr {
    val type: IrType
    val span: SourceSpan

    data class Atom(
        val atom: IrAtom,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType get() = atom.type
    }

    data class Unary(
        val op: IrUnaryOp,
        val operand: IrAtom,
        override val type: IrType,
        override val span: SourceSpan,
    ) : IrExpr

    data class Binary(
        val op: IrBinaryOp,
        val left: IrAtom,
        val right: IrAtom,
        override val type: IrType,
        override val span: SourceSpan,
    ) : IrExpr

    data class Cast(
        val operand: IrAtom,
        val targetType: IrType,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType get() = targetType
    }

    data class ArrayLen(
        val array: IrAtom,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType = IrType.I32
    }

    data class ArrayGet(
        val array: IrAtom,
        val index: IrAtom,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType = IrType.I32
    }
}

/**
 * Sequenced IR statement inside an [IrBlock]. Every statement carries its originating [SourceSpan].
 */
sealed interface IrStmt {
    val span: SourceSpan

    data class EvalTemp(
        val tempId: Int,
        val type: IrType,
        val expr: IrExpr,
        override val span: SourceSpan,
    ) : IrStmt

    data class AssignTemp(
        val tempId: Int,
        val type: IrType,
        val value: IrAtom,
        override val span: SourceSpan,
    ) : IrStmt

    data class StoreLocal(
        val localId: Int,
        val value: IrAtom,
        override val span: SourceSpan,
    ) : IrStmt

    data class StoreGlobal(
        val globalId: String,
        val value: IrAtom,
        override val span: SourceSpan,
    ) : IrStmt

    /**
     * Zero-initializes static frame backing slot [slotId] of length [length] and writes the
     * resulting `(data, len)` slice view into [destTempId]. Re-zeroed on every execution
     * (including every loop iteration).
     */
    data class AllocIntArray(
        val slotId: Int,
        val length: Int,
        val destTempId: Int,
        override val span: SourceSpan,
    ) : IrStmt

    data class ArraySet(
        val array: IrAtom,
        val index: IrAtom,
        val value: IrAtom,
        override val span: SourceSpan,
    ) : IrStmt

    data class Call(
        val targetFunctionId: String,
        val args: List<IrAtom>,
        val destTempId: Int?,
        val returnType: IrType,
        override val span: SourceSpan,
    ) : IrStmt

    data class IntrinsicCall(
        val intrinsicId: String,
        val args: List<IrAtom>,
        val destTempId: Int?,
        val returnType: IrType,
        override val span: SourceSpan,
    ) : IrStmt
}

sealed interface IrTerminator {
    val span: SourceSpan

    data class Goto(
        val targetBlockId: Int,
        override val span: SourceSpan,
    ) : IrTerminator

    data class Branch(
        val condition: IrAtom,
        val trueBlockId: Int,
        val falseBlockId: Int,
        override val span: SourceSpan,
    ) : IrTerminator

    data class Return(
        val value: IrAtom?,
        override val span: SourceSpan,
    ) : IrTerminator

    data class Fault(
        val kind: IrFaultKind,
        val detail: String,
        override val span: SourceSpan,
    ) : IrTerminator
}

data class IrBlock(
    val id: Int,
    val label: String,
    val statements: List<IrStmt>,
    val terminator: IrTerminator,
)

data class IrParam(
    val index: Int,
    val name: String,
    val refName: String,
    val type: IrType,
    val span: SourceSpan,
)

data class IrLocal(
    val id: Int,
    val name: String,
    val refName: String,
    val type: IrType,
    val isMutable: Boolean,
    val span: SourceSpan,
)

data class IrTempDecl(
    val id: Int,
    val type: IrType,
)

data class IrArraySlot(
    val slotId: Int,
    val length: Int,
    val span: SourceSpan,
)

data class IrFunction(
    val id: String,
    val kotlinName: String,
    val moduleId: String,
    val packageName: String,
    val params: List<IrParam>,
    val returnType: IrType,
    val locals: List<IrLocal>,
    val temps: List<IrTempDecl>,
    val arraySlots: List<IrArraySlot>,
    val blocks: List<IrBlock>,
    val isEntry: Boolean,
    val isSyntheticInitializer: Boolean = false,
    val span: SourceSpan,
)

data class IrGlobal(
    val id: String,
    val kotlinName: String,
    val moduleId: String,
    val packageName: String,
    val type: IrType,
    val isMutable: Boolean,
    val constantInit: IrAtom?,
    val initFunctionId: String?,
    val span: SourceSpan,
)

/**
 * Explicit allowlist contract for a board/host native intrinsic callable from Kotl firmware.
 */
data class IntrinsicContract(
    val id: String,
    val kotlinName: String,
    val cSymbol: String,
    val paramTypes: List<IrType>,
    val returnType: IrType,
    val paramNames: List<String> = paramTypes.indices.map { "p$it" },
    val hasSideEffects: Boolean = true,
    val description: String = "",
) {
    init {
        require(paramNames.size == paramTypes.size) {
            "Intrinsic '$id' paramNames (${paramNames.size}) must match paramTypes (${paramTypes.size})"
        }
        require(paramNames.distinct().size == paramNames.size) {
            "Intrinsic '$id' has duplicate parameter names: $paramNames"
        }
    }
}

/**
 * Standard Phase 5 board & host intrinsic contracts shared by `:compiler`, `:compiler-embedded`,
 * and `:board-pico`.
 */
object StandardBoardIntrinsics {
    val GPIO_INIT = IntrinsicContract(
        id = "board.gpioInit",
        kotlinName = "gpioInit",
        cSymbol = "kotl_board_gpio_init",
        paramTypes = listOf(IrType.I32, IrType.BOOL),
        paramNames = listOf("pin", "output"),
        returnType = IrType.UNIT,
        description = "Initialize a GPIO pin as output (true) or input (false)",
    )
    val GPIO_SET = IntrinsicContract(
        id = "board.gpioSet",
        kotlinName = "gpioSet",
        cSymbol = "kotl_board_gpio_set",
        paramTypes = listOf(IrType.I32, IrType.BOOL),
        paramNames = listOf("pin", "high"),
        returnType = IrType.UNIT,
        description = "Drive a GPIO output pin high (true) or low (false)",
    )
    val GPIO_GET = IntrinsicContract(
        id = "board.gpioGet",
        kotlinName = "gpioGet",
        cSymbol = "kotl_board_gpio_get",
        paramTypes = listOf(IrType.I32),
        paramNames = listOf("pin"),
        returnType = IrType.BOOL,
        description = "Read logic level of a GPIO pin",
    )
    val ADC_READ = IntrinsicContract(
        id = "board.adcRead",
        kotlinName = "adcRead",
        cSymbol = "kotl_board_adc_read",
        paramTypes = listOf(IrType.I32),
        paramNames = listOf("channel"),
        returnType = IrType.I32,
        description = "Read synchronous 12-bit ADC sample from channel",
    )
    val SLEEP_MS = IntrinsicContract(
        id = "board.sleepMs",
        kotlinName = "sleepMs",
        cSymbol = "kotl_board_sleep_ms",
        paramTypes = listOf(IrType.I32),
        paramNames = listOf("ms"),
        returnType = IrType.UNIT,
        description = "Sleep synchronously for the given number of milliseconds",
    )
    val TICKS_MS = IntrinsicContract(
        id = "board.ticksMs",
        kotlinName = "ticksMs",
        cSymbol = "kotl_board_ticks_ms",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.I32,
        description = "Read monotonic millisecond counter",
    )
    val TRACE_EVENT = IntrinsicContract(
        id = "host.traceEvent",
        kotlinName = "traceEvent",
        cSymbol = "kotl_board_trace_event",
        paramTypes = listOf(IrType.I32, IrType.I32),
        paramNames = listOf("tag", "value"),
        returnType = IrType.UNIT,
        description = "Emit a deterministic (tag, value) trace event for host differential tests",
    )

    val RP2040_CORE: List<IntrinsicContract> = listOf(
        GPIO_INIT,
        GPIO_SET,
        GPIO_GET,
        ADC_READ,
        SLEEP_MS,
        TICKS_MS,
    )

    val ALL: List<IntrinsicContract> = RP2040_CORE + TRACE_EVENT
}

enum class IrSymbolKind {
    FUNCTION,
    GLOBAL,
    INTRINSIC,
    CLASS,
}

data class IrSymbolDecision(
    val kind: IrSymbolKind,
    val id: String,
    val kotlinName: String,
    val moduleId: String,
    val retained: Boolean,
    val reason: String,
)

data class IrModule(
    val entryFunctionId: String,
    val functions: List<IrFunction>,
    val globals: List<IrGlobal>,
    val intrinsics: List<IntrinsicContract>,
    val noFloat: Boolean,
    val prePrunedSymbols: List<IrSymbolDecision> = emptyList(),
)

data class LoweringConfig(
    val allowFloatingPoint: Boolean = false,
    val intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
    val maxStaticArrayLength: Int = 16_384,
    val entryFunctionName: String = "main",
    /**
     * When `true`, computes static reachability over the checked frontend graph before lowering
     * so unrelated library functions containing non-firmware constructs (e.g. Strings, classes,
     * floats) are safely excluded and recorded in [IrModule.prePrunedSymbols] instead of failing
     * the build. When `false`, lowers every declaration in the graph (useful for inspecting
     * unpruned IR or testing strict rejection of declarations).
     */
    val pruneUnreachableBeforeLowering: Boolean = false,
)

/**
 * Structured fail-closed allowlist diagnostic carrying exact source location and reason.
 */
data class IrAllowlistError(
    val code: String,
    val file: String,
    val line: Int,
    val col: Int,
    val reason: String,
) {
    constructor(code: String, span: SourceSpan, reason: String) : this(
        code = code,
        file = span.file,
        line = span.line,
        col = span.col,
        reason = reason,
    )

    override fun toString(): String = "$code $file:$line:$col $reason"
}

class IrLoweringException(
    val errors: List<IrAllowlistError>,
) : RuntimeException(
    "Kotl IR lowering rejected program with ${errors.size} error(s):\n" +
        errors.joinToString("\n") { "  - $it" }
)

data class IrVerificationError(
    val code: String,
    val functionId: String?,
    val blockId: Int?,
    val span: SourceSpan?,
    val message: String,
) {
    override fun toString(): String {
        val loc = span?.let { "${it.file}:${it.line}:${it.col}" } ?: "<ir>"
        val fn = functionId?.let { " [$it${blockId?.let { b -> "#bb_$b" }.orEmpty()}]" }.orEmpty()
        return "$code $loc$fn $message"
    }
}

class IrVerificationException(
    val errors: List<IrVerificationError>,
) : RuntimeException(
    "Kotl IR verification failed with ${errors.size} error(s):\n" +
        errors.joinToString("\n") { "  - $it" }
)
