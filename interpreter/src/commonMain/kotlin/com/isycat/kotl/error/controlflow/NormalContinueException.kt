package com.isycat.kotl.error.controlflow

class NormalContinueException(val label: String = "") : NormalControlFlowException("Continue")
