package com.example.tools

import com.example.agent.PermissionRiskLevel
import org.json.JSONObject

data class ToolParamSpec(
    val name: String,
    val type: String, // "string", "integer", "boolean"
    val required: Boolean,
    val description: String,
    val enumValues: Set<String>? = null,
    val minInt: Long? = null,
    val maxInt: Long? = null,
    val maxLength: Int? = null,
)

data class ToolSchema(
    val parameters: List<ToolParamSpec>,
) {
    fun validate(args: JSONObject): List<String> {
        val errors = mutableListOf<String>()
        val allowedNames = parameters.mapTo(HashSet()) { it.name }

        val keysIter = args.keys()
        while (keysIter.hasNext()) {
            val key = keysIter.next()
            if (key !in allowedNames) {
                errors.add("Parâmetro desconhecido ou não permitido: '$key'.")
            }
        }

        for (spec in parameters) {
            val hasKey = args.has(spec.name) && !args.isNull(spec.name)
            if (spec.required && !hasKey) {
                errors.add("Parâmetro obrigatório ausente: '${spec.name}'.")
                continue
            }
            if (hasKey) {
                val value = args.get(spec.name)
                when (spec.type) {
                    "string" -> {
                        if (value !is String) {
                            errors.add("'${spec.name}' deve ser string.")
                        } else {
                            if (spec.maxLength != null && value.length > spec.maxLength) {
                                errors.add("'${spec.name}' excede o limite de ${spec.maxLength} caracteres.")
                            }
                            if (spec.enumValues != null && value !in spec.enumValues) {
                                errors.add("'${spec.name}' deve ser um de: ${spec.enumValues.joinToString(", ")}.")
                            }
                        }
                    }
                    "integer" -> {
                        if (value !is Int && value !is Long) {
                            errors.add("'${spec.name}' deve ser número inteiro.")
                        } else {
                            val longVal = (value as Number).toLong()
                            if (spec.minInt != null && longVal < spec.minInt) {
                                errors.add("'${spec.name}' deve ser >= ${spec.minInt}.")
                            }
                            if (spec.maxInt != null && longVal > spec.maxInt) {
                                errors.add("'${spec.name}' deve ser <= ${spec.maxInt}.")
                            }
                        }
                    }
                    "boolean" -> {
                        if (value !is Boolean) {
                            errors.add("'${spec.name}' deve ser booleano.")
                        }
                    }
                }
            }
        }
        return errors
    }

    fun describeCompact(): String = parameters.joinToString(", ") { p ->
        "${p.name}:${p.type}${if (p.required) "*" else ""}"
    }
}

data class ToolExecutionResult(
    val toolName: String,
    val success: Boolean,
    val verified: Boolean,
    val summary: String,
    val outputData: String,
    val requiresApprovalId: String? = null,
    val errorCode: String? = null,
)

interface JarvisTool {
    val name: String
    val description: String
    val riskLevel: PermissionRiskLevel
    val schema: ToolSchema

    suspend fun execute(args: JSONObject): ToolExecutionResult
}
