# Kotl Generated Language Feature Matrix (`core-1`)

Generated automatically from **71** executable conformance fixtures (`./gradlew :benchmarks:generateFeatureMatrix`) and verified against drift by `:benchmarks:jvmTest` (`FeatureMatrixTest`).

- **Interpreter (`:interpreter` + `:stdlib`)**: **71 / 71** supported (every fixture parsed, type-checked, requirement-verified, and executed).
- **Firmware (`:compiler` + Phase 6 `KOTL-XMM` verifier + `:compiler-embedded` C11, strict no-float profile shared across RP2040, RP2350 Arm, and ESP32-C3; per-board intrinsics and evidence scopes defined in `:board-pico` / `:board-esp32`)**: **45 / 71** supported; **26 / 71** rejected with explicit target diagnostics.
- **Invariant**: Every firmware-supported feature is also supported by the interpreter (zero compiler-exclusive features).

| Feature ID | Baseline | Fixture | Interpreter | Firmware (No-Float C11) | Firmware Diagnostic / Note |
|---|---|---|---|---|---|
| `baseline.boolean` | yes | `core-1/baseline.boolean` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `baseline.control-flow` | yes | `core-1/baseline.control-flow` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `baseline.functions` | yes | `core-1/baseline.functions` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `baseline.int` | yes | `core-1/baseline.int` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `baseline.locals` | yes | `core-1/baseline.locals` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `baseline.loops` | yes | `core-1/baseline.loops` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `calls.bitwise` | no | `core-1/calls.bitwise` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `calls.callable-reference` | no | `core-1/calls.callable-reference` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `calls.capturing-lambda` | no | `core-1/calls.capturing-lambda` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `calls.infix` | no | `core-1/calls.infix` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `calls.inline` | no | `core-1/calls.inline` | supported | unsupported | KOTL-IR-NONLOCAL-RETURN: Non-local bare 'return' inside non-inline lambda is rejected; use labeled 'return@<label>' |
| `calls.lambda` | no | `core-1/calls.lambda` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `calls.operator-invoke` | no | `core-1/calls.operator-invoke` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `calls.operator-overloading` | no | `core-1/calls.operator-overloading` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `calls.recursion` | no | `core-1/calls.recursion` | supported | unsupported | KOTL-IR-RECURSION: Direct or mutual recursion is rejected: fixture#sum(Int) -> fixture#sum(Int) |
| `calls.shifts` | no | `core-1/calls.shifts` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `calls.tailrec` | no | `core-1/calls.tailrec` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `checks.identity-equality` | no | `core-1/checks.identity-equality` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `checks.null-assertion` | no | `core-1/checks.null-assertion` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `checks.smart-cast` | no | `core-1/checks.smart-cast` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `checks.type-cast` | no | `core-1/checks.type-cast` | supported | unsupported | KOTL-IR-DISALLOWED-TYPE: Type 'Any' is outside the allowlist |
| `memory.borrow` | no | `core-1/memory.borrow` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `memory.reclaim` | no | `core-1/memory.reclaim` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `memory.surrender` | no | `core-1/memory.surrender` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.binary-literal` | no | `core-1/syntax.binary-literal` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.class` | no | `core-1/syntax.class` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.companion-object` | no | `core-1/syntax.companion-object` | supported | unsupported | KOTL-IR-UNRESOLVED-VAR: Unresolved variable reference 'Holder' (ref='Holder') |
| `syntax.const-val` | no | `core-1/syntax.const-val` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.data-class` | no | `core-1/syntax.data-class` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.default-arguments` | no | `core-1/syntax.default-arguments` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.delegation` | no | `core-1/syntax.delegation` | supported | unsupported | KOTL-IRV-UNDEF-LOCAL: Local 'x' (lv_0) used before definite assignment |
| `syntax.destructuring` | no | `core-1/syntax.destructuring` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.enum-class` | no | `core-1/syntax.enum-class` | supported | unsupported | KOTL-IR-CLASS-UNSUPPORTED: Only simple final/data classes without inheritance or class type parameters are supported in Phase 7 ('Mode') |
| `syntax.extension-function` | no | `core-1/syntax.extension-function` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.extension-property` | no | `core-1/syntax.extension-property` | supported | unsupported | KOTL-IR-GLOBAL-UNSUPPORTED: Top-level property 'twice' with receiver, custom accessor, or delegate is rejected |
| `syntax.fun-interface` | no | `core-1/syntax.fun-interface` | supported | unsupported | KOTL-IR-CLASS-UNSUPPORTED: Only simple final/data classes without inheritance or class type parameters are supported in Phase 7 ('Op') |
| `syntax.hex-literal` | no | `core-1/syntax.hex-literal` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.interface` | no | `core-1/syntax.interface` | supported | unsupported | KOTL-IR-CLASS-UNSUPPORTED: Only simple final/data classes without inheritance or class type parameters are supported in Phase 7 ('Source') |
| `syntax.labels` | no | `core-1/syntax.labels` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.named-arguments` | no | `core-1/syntax.named-arguments` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.object` | no | `core-1/syntax.object` | supported | unsupported | KOTL-IR-CLASS-UNSUPPORTED: Only simple final/data classes without inheritance or class type parameters are supported in Phase 7 ('Cfg') |
| `syntax.packages-imports` | no | `core-1/syntax.packages-imports` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.sealed-class` | no | `core-1/syntax.sealed-class` | supported | unsupported | KOTL-IR-CLASS-UNSUPPORTED: Only simple final/data classes without inheritance or class type parameters are supported in Phase 7 ('Expr') |
| `syntax.secondary-constructor` | no | `core-1/syntax.secondary-constructor` | supported | unsupported | KOTL-IR-CALL-ARG: Invalid or unknown argument '#1' for 'Box' |
| `syntax.spread` | no | `core-1/syntax.spread` | supported | unsupported | KOTL-IR-VARARG: Vararg parameter 'xs' is rejected |
| `syntax.string-template` | no | `core-1/syntax.string-template` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.try-catch` | no | `core-1/syntax.try-catch` | supported | unsupported | KOTL-IR-TRY-UNSUPPORTED: 'try'/'catch'/'finally' is rejected |
| `syntax.typealias` | no | `core-1/syntax.typealias` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.value-class` | no | `core-1/syntax.value-class` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.vararg` | no | `core-1/syntax.vararg` | supported | unsupported | KOTL-IR-VARARG: Vararg parameter 'xs' is rejected |
| `syntax.visibility` | no | `core-1/syntax.visibility` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `syntax.when` | no | `core-1/syntax.when` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `types.array` | no | `core-1/types.array` | supported | unsupported | KOTL-IR-GENERIC-TYPE: Generic type 'Array<Int>' is rejected |
| `types.byte` | no | `core-1/types.byte` | supported | unsupported | KOTL-IR-DISALLOWED-TYPE: Type 'Byte' is outside the allowlist |
| `types.byte-array` | no | `core-1/types.byte-array` | supported | unsupported | KOTL-IR-DISALLOWED-TYPE: Type 'ByteArray' is outside the allowlist |
| `types.char` | no | `core-1/types.char` | supported | unsupported | KOTL-IR-DISALLOWED-TYPE: Type 'Char' is outside the allowlist |
| `types.double` | no | `core-1/types.double` | supported | unsupported | KOTL-IR-NO-FLOAT: Floating-point type 'Double' is rejected under no-float profile |
| `types.float` | no | `core-1/types.float` | supported | unsupported | KOTL-IR-NO-FLOAT: Floating-point type 'Float' is rejected under no-float profile |
| `types.function-types` | no | `core-1/types.function-types` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `types.generics` | no | `core-1/types.generics` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `types.int-array` | no | `core-1/types.int-array` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `types.long` | no | `core-1/types.long` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `types.nullable` | no | `core-1/types.nullable` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `types.primitive-array` | no | `core-1/types.primitive-array` | supported | unsupported | KOTL-IR-DISALLOWED-TYPE: Type 'LongArray' is outside the allowlist |
| `types.short` | no | `core-1/types.short` | supported | unsupported | KOTL-IR-DISALLOWED-TYPE: Type 'Short' is outside the allowlist |
| `types.string` | no | `core-1/types.string` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `types.ubyte` | no | `core-1/types.ubyte` | supported | unsupported | KOTL-IR-DISALLOWED-TYPE: Type 'UByte' is outside the allowlist |
| `types.uint` | no | `core-1/types.uint` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `types.ulong` | no | `core-1/types.ulong` | supported | supported | Verified IR + storage plan + freestanding C11 |
| `types.unsigned-array` | no | `core-1/types.unsigned-array` | supported | unsupported | KOTL-IR-DISALLOWED-TYPE: Type 'UIntArray' is outside the allowlist |
| `types.ushort` | no | `core-1/types.ushort` | supported | unsupported | KOTL-IR-DISALLOWED-TYPE: Type 'UShort' is outside the allowlist |
