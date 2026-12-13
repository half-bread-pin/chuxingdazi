package com.visualzyzy.chuxingdazi.data.appfunctions.model

import androidx.appfunctions.AppFunctionInstruction
import androidx.appfunctions.AppFunctionSerializable

/**
 * 三态文本写入协议：外层缺省表示不改；value=null 清空；value 非空设为该值；
 * 空对象反序列化后得到的值同样是 null，与 `{"value":null}` 同义。
 */
@AppFunctionInstruction("三态文本：缺省不改、`{\"value\":null}` 清空、`{\"value\":\"x\"}` 设为；空对象等同清空。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class SetFieldText(
    @property:AppFunctionInstruction("可空；null=清空，外层缺失才不改")
    val value: String?,
)
