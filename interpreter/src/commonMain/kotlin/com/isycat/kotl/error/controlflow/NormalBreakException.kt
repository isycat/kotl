package com.isycat.kotl.error.controlflow

class NormalBreakException(val label: String = "") : NormalControlFlowException("Break")
