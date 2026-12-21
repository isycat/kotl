package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.StdlibOperationRegistry
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan

/**
 * Typed, immutable, CFG/block-based Intermediate Representation for the Kotl native compiler
 * (Phase 5 baseline + Phase 7 idiomatic extensions: structs, nullable tagged optionals,
 * bounded string views/buffers, captured cells, caller-owned result slots, and closed callback slots).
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

    /**
     * Immutable value struct (e.g. immutable `data class Vec2(val x: Int, val y: Int)`),
     * passed and returned by value with structural field equality.
     */
    data class StructVal(val structId: String) : IrType {
        override val displayName: String = structId.substringAfterLast('.')
    }

    /**
     * Reference pointer (`kotl_struct_<id> *`) to a verified frame or caller-owned struct slot,
     * preserving Kotlin reference aliasing and mutable identity (`val b = a; a.x = 3` -> `b.x == 3`).
     */
    data class StructRef(val structId: String) : IrType {
        override val displayName: String = "&${structId.substringAfterLast('.')}"
    }

    /**
     * Tagged optional `struct { bool has_value; T value; }` preserving ALL valid bit patterns
     * of [inner] (including `Int.MIN_VALUE`, `0`, `false`, empty string).
     */
    data class Nullable(val inner: IrType) : IrType {
        override val displayName: String = "${inner.displayName}?"
    }

    /**
     * Zero-heap UTF-8 string view (`struct { const uint8_t *data; int32_t byte_len; }`),
     * optionally carrying a compile-time proven [maxByteLength] upper bound.
     */
    data class StrView(val maxByteLength: Int? = null) : IrType {
        override val displayName: String =
            if (maxByteLength != null) "String[<= $maxByteLength B]" else "String"
    }

    /**
     * Address-taken shared mutable local cell (`T *`) passed synchronously to capturing lambdas
     * so multiple lambdas capturing the same mutable local observe each other's writes.
     */
    data class MutCell(val inner: IrType) : IrType {
        override val displayName: String = "Cell<${inner.displayName}>"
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
        if (this is StrView && target is StrView) {
            return target.maxByteLength == null ||
                (this.maxByteLength != null && this.maxByteLength <= target.maxByteLength)
        }
        if (this is Nullable && target is Nullable) {
            return this.inner.isAssignableTo(target.inner)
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
    NULL_POINTER(4),
    ILLEGAL_ARGUMENT(5),
    NO_SUCH_ELEMENT(6),
}

data class IrStructField(
    val index: Int,
    val name: String,
    val refName: String,
    val type: IrType,
    val isMutable: Boolean,
    val span: SourceSpan,
)

data class IrStructDef(
    val id: String,
    val kotlinName: String,
    val fqn: String,
    val moduleId: String,
    val isData: Boolean,
    val hasMutableFields: Boolean,
    val fields: List<IrStructField>,
    val span: SourceSpan,
)

data class IrStringLiteral(
    val id: Int,
    val utf8Bytes: List<Byte>,
    val value: String,
)

data class IrStructSlot(
    val slotId: Int,
    val structId: String,
    val span: SourceSpan,
)

data class IrByteBufSlot(
    val slotId: Int,
    val capacityBytes: Int,
    val span: SourceSpan,
)

/**
 * Declares that an [IrFunction] writes its newly constructed aggregate return value directly
 * into a caller-allocated out-pointer (`CALLER_SLOT`) verified by `StorageAnalyzer` and
 * `StoragePlanValidator`.
 */
sealed interface IrCallerSlotReturn {
    data class IntArraySlot(val slotId: Int, val length: Int) : IrCallerSlotReturn
    data class StructSlot(val slotId: Int, val structId: String) : IrCallerSlotReturn
}

data class IrCallbackHandlerEntry(
    val tag: Int,
    val handlerFunctionId: String,
    val capturedParamTypes: List<IrType>,
    val span: SourceSpan,
)

data class IrCallbackSlot(
    val slotId: String,
    val maxRegistrations: Int = 1,
    val handlers: List<IrCallbackHandlerEntry> = emptyList(),
    val span: SourceSpan,
)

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

    data class ConstNull(val innerType: IrType) : IrAtom {
        override val type: IrType = IrType.Nullable(innerType)
    }

    data class ConstStr(val literalId: Int, val byteLen: Int) : IrAtom {
        override val type: IrType = IrType.StrView(maxByteLength = byteLen)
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
        val boundsChecked: Boolean = true,
    ) : IrExpr {
        override val type: IrType = IrType.I32
    }

    /** Wraps a non-null [value] into `Nullable(innerType)`. */
    data class WrapNullable(
        val value: IrAtom,
        val innerType: IrType,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType = IrType.Nullable(innerType)
    }

    /** Returns `true` iff [operand] (`Nullable(_)`) holds null (`!has_value`). */
    data class IsNull(
        val operand: IrAtom,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType = IrType.BOOL
    }

    /** Unwraps [operand] (`Nullable(T)`); if [checked] is true, traps `KOTL_FAULT_NULL_POINTER` on null. */
    data class UnwrapNullable(
        val operand: IrAtom,
        val checked: Boolean = true,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType get() = (operand.type as IrType.Nullable).inner
    }

    /** Reads field [fieldIndex] of a [IrType.StructVal] or [IrType.StructRef]. */
    data class FieldGet(
        val target: IrAtom,
        val structId: String,
        val fieldIndex: Int,
        override val type: IrType,
        override val span: SourceSpan,
    ) : IrExpr

    /** Constructs an immutable [IrType.StructVal] directly from flattened [fieldValues]. */
    data class ConstructStructVal(
        val structId: String,
        val fieldValues: List<IrAtom>,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType = IrType.StructVal(structId)
    }

    /** Produces `&lv_<localId>` as a [IrType.MutCell] for synchronous capturing closures. */
    data class AddrOfLocal(
        val localId: Int,
        val innerType: IrType,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType = IrType.MutCell(innerType)
    }

    /** Dereferences a [IrType.MutCell] (`*cell`). */
    data class LoadCell(
        val cell: IrAtom,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType get() = (cell.type as IrType.MutCell).inner
    }

    /** Computes Kotlin UTF-16 `String.length` over a UTF-8 [IrType.StrView]. */
    data class StrUtf16Len(
        val str: IrAtom,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType = IrType.I32
    }

    /** Reads O(1) UTF-8 byte length of a [IrType.StrView] (used for `isEmpty()` / `isNotEmpty()`). */
    data class StrByteLen(
        val str: IrAtom,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType = IrType.I32
    }

    /** Byte-exact structural equality (`==` / `!=`) between two [IrType.StrView] values. */
    data class StrEq(
        val left: IrAtom,
        val right: IrAtom,
        val negate: Boolean,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType = IrType.BOOL
    }

    /** Creates a bounded slice view `(array.data, length)` whose runtime length <= capacity. */
    data class SliceView(
        val array: IrAtom,
        val length: IrAtom,
        val maxLength: Int? = null,
        override val span: SourceSpan,
    ) : IrExpr {
        override val type: IrType = IrType.IntArray(fixedLength = maxLength)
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
        val skipZeroInit: Boolean = false,
    ) : IrStmt

    data class ArraySet(
        val array: IrAtom,
        val index: IrAtom,
        val value: IrAtom,
        override val span: SourceSpan,
        val boundsChecked: Boolean = true,
    ) : IrStmt

    /**
     * Initializes static frame (or caller-provided) struct backing slot [slotId] for [structId]
     * with [fieldValues] and writes its [IrType.StructRef] pointer into [destTempId].
     */
    data class AllocStruct(
        val slotId: Int,
        val structId: String,
        val fieldValues: List<IrAtom>,
        val destTempId: Int,
        override val span: SourceSpan,
    ) : IrStmt

    /** Mutates field [fieldIndex] of a [IrType.StructRef] instance in-place. */
    data class FieldSet(
        val target: IrAtom,
        val structId: String,
        val fieldIndex: Int,
        val value: IrAtom,
        override val span: SourceSpan,
    ) : IrStmt

    /** Writes [value] into a shared captured mutable cell (`*cell = value`). */
    data class StoreCell(
        val cell: IrAtom,
        val value: IrAtom,
        override val span: SourceSpan,
    ) : IrStmt

    /**
     * Formats [parts] into verified stack byte buffer slot [slotId] of proven worst-case
     * capacity [capacityBytes] and writes the resulting [IrType.StrView] into [destTempId].
     */
    data class FormatString(
        val slotId: Int,
        val capacityBytes: Int,
        val parts: List<IrAtom>,
        val destTempId: Int,
        override val span: SourceSpan,
    ) : IrStmt

    /** Registers closed callback handler [handlerTag] into finite callback slot [slotId]. */
    data class RegisterCallback(
        val slotId: String,
        val handlerTag: Int,
        val handlerFunctionId: String,
        val capturedAtoms: List<IrAtom>,
        val capturedLocalIds: List<Int>,
        override val span: SourceSpan,
    ) : IrStmt

    /** Dispatches the currently registered handler in finite callback slot [slotId] (no-op if empty). */
    data class DispatchCallback(
        val slotId: String,
        override val span: SourceSpan,
    ) : IrStmt

    /** Clears/deregisters finite callback slot [slotId]. */
    data class ClearCallback(
        val slotId: String,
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

    /** Zero-runtime-cost XMM marker opening an explicit deterministic reclaim scope. */
    data class EnterReclaimScope(
        val scopeId: Int,
        override val span: SourceSpan,
    ) : IrStmt

    /** Zero-runtime-cost XMM marker closing an explicit deterministic reclaim scope. */
    data class ExitReclaimScope(
        val scopeId: Int,
        override val span: SourceSpan,
    ) : IrStmt

    /** Zero-runtime-cost XMM marker opening an explicit scoped borrow of [target]. */
    data class BeginBorrow(
        val borrowId: Int,
        val target: IrAtom,
        override val span: SourceSpan,
    ) : IrStmt

    /** Zero-runtime-cost XMM marker closing an explicit scoped borrow. */
    data class EndBorrow(
        val borrowId: Int,
        override val span: SourceSpan,
    ) : IrStmt

    /** Zero-runtime-cost XMM marker recording an explicit ownership surrender of [target]. */
    data class SurrenderValue(
        val target: IrAtom,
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

    data class Switch(
        val subject: IrAtom,
        val cases: List<Pair<Long, Int>>,
        val defaultBlockId: Int,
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
    val isCapturedCell: Boolean = false,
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
    val structSlots: List<IrStructSlot> = emptyList(),
    val byteBufSlots: List<IrByteBufSlot> = emptyList(),
    val callerSlotReturn: IrCallerSlotReturn? = null,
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
 * Standard Phase 5 & Phase 7 board & host intrinsic contracts shared by `:compiler`,
 * `:compiler-embedded`, and `:board-pico`.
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
    val READ_ADC = IntrinsicContract(
        id = "board.readAdc",
        kotlinName = "readAdc",
        cSymbol = "kotl_board_read_adc",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.I32,
        description = "Read synchronous 12-bit sample from RP2040 default ADC channel 0",
    )
    val WRITE_LED = IntrinsicContract(
        id = "board.writeLed",
        kotlinName = "writeLed",
        cSymbol = "kotl_board_write_led",
        paramTypes = listOf(IrType.BOOL),
        paramNames = listOf("on"),
        returnType = IrType.UNIT,
        description = "Drive RP2040 onboard LED (GPIO 25) on (true) or off (false)",
    )
    val WRITE_LOG = IntrinsicContract(
        id = "board.writeLog",
        kotlinName = "writeLog",
        cSymbol = "kotl_board_write_log",
        paramTypes = listOf(IrType.StrView()),
        paramNames = listOf("msg"),
        returnType = IrType.UNIT,
        description = "Emit a bounded UTF-8 log message (non-retaining, capped by outputMaxBytes)",
    )
    val DMA_SEND_STRING = IntrinsicContract(
        id = "board.dmaSendString",
        kotlinName = "dmaSendString",
        cSymbol = "kotl_board_dma_send_string",
        paramTypes = listOf(IrType.StrView()),
        paramNames = listOf("msg"),
        returnType = IrType.UNIT,
        description = "Asynchronous DMA string transmit retaining pointer until completion (rejects frame-local formatted buffers)",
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
    /** RP2040 hardware watchdog maximum timeout in milliseconds (24-bit WATCHDOG_LOAD / 2 ticks per us, errata RP2040-E1). */
    const val WATCHDOG_MAX_TIMEOUT_MS: Int = 8388

    val WATCHDOG_ENABLE = IntrinsicContract(
        id = "board.watchdogEnable",
        kotlinName = "watchdogEnable",
        cSymbol = "kotl_board_watchdog_enable",
        paramTypes = listOf(IrType.I32),
        paramNames = listOf("timeoutMs"),
        returnType = IrType.UNIT,
        description = "Arm the hardware watchdog timer with a millisecond timeout in 1..8388",
    )
    val WATCHDOG_FEED = IntrinsicContract(
        id = "board.watchdogFeed",
        kotlinName = "watchdogFeed",
        cSymbol = "kotl_board_watchdog_feed",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.UNIT,
        description = "Reset/feed the hardware watchdog timer to prevent timeout reset",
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
        READ_ADC,
        WRITE_LED,
        WRITE_LOG,
        SLEEP_MS,
        TICKS_MS,
        WATCHDOG_ENABLE,
        WATCHDOG_FEED,
    )

    val ALL: List<IntrinsicContract> = RP2040_CORE + listOf(TRACE_EVENT, DMA_SEND_STRING)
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
    val structs: List<IrStructDef> = emptyList(),
    val stringLiterals: List<IrStringLiteral> = emptyList(),
    val callbackSlots: List<IrCallbackSlot> = emptyList(),
    val callerSlotFunctionIds: Set<String> = emptySet(),
)

/**
 * Compiler lowering language slice profile.
 */
enum class LoweringProfile {
    /** Phase 5 minimal scalar + IntArray prototype allowlist. */
    PHASE5_MINIMAL,

    /** Phase 7 idiomatic Kotl slice (extensions, simple classes/operators, nullable, generics, closures, fused sequences, bounded strings, caller-slot returns). */
    PHASE7_IDIOMATIC,
}

/**
 * Lowering mode for lazy `Sequence` pipelines.
 */
enum class SequenceLoweringMode {
    /** Default: single zero-heap fused loop with short-circuiting, zero intermediate buffers or iterator machinery. */
    FUSED,

    /** Test-only slow reference lowering: explicit per-stage zero-heap pull state slots for differential verification against FUSED and :interpreter. */
    REFERENCE_UNFUSED,
}

data class LoweringConfig(
    val allowFloatingPoint: Boolean = false,
    val intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
    val maxStaticArrayLength: Int = 16_384,
    val entryFunctionName: String = "main",
    /**
     * When `true`, computes static reachability over the checked frontend graph before lowering
     * so unrelated library functions containing non-firmware constructs (e.g. floats, JVM APIs)
     * are safely excluded and recorded in [IrModule.prePrunedSymbols] instead of failing the build.
     */
    val pruneUnreachableBeforeLowering: Boolean = false,
    val profile: LoweringProfile = LoweringProfile.PHASE5_MINIMAL,
    val sequenceLoweringMode: SequenceLoweringMode = SequenceLoweringMode.FUSED,
    val maxFormattedStringBytes: Int = 256,
    val operationRegistry: StdlibOperationRegistry = StdlibOperationRegistry.V1,
    val memoryExplicitness: MemoryExplicitnessPolicy = MemoryExplicitnessPolicy.DEFAULT,
) {
    fun withCompilerFlags(flags: Iterable<String>): LoweringConfig =
        copy(memoryExplicitness = memoryExplicitness.narrowFrom(MemoryExplicitnessPolicy.fromCompilerFlags(flags)))
}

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
