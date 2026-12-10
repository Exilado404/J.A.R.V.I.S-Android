package com.example.tools

import com.example.agent.PermissionRiskLevel
import org.json.JSONObject

data class ToolParamSpec(
    val name: String,
    val type: String, // "string", "integer", "boolean"
    val required: Boolean,
    val description: String,
)

data class ToolSchema(
    val parameters: List<ToolParamSpec>,
) {
    fun validate(args: JSONObject): List<String> {
        val errors = mutableListOf<String>()
        for (spec in parameters) {
            val hasKey = args.has(spec.name) && !args.isNull(spec.name)
            if (spec.required && !hasKey) {
                errors.add("Parâmetro obrigatório ausente: '${spec.name}'.")
                continue
            }
            if (hasKey) {
                val value = args.get(spec.name)
                when (spec.type) {
                    "string" -> if (value !is String) errors.add("'${spec.name}' deve ser string.")
                    "integer" -> if (value !is Number) errors.add("'${spec.name}' deve ser inteiro.")
                    "boolean" -> if (value !is Boolean) errors.add("'${spec.name}' deve ser booleano.")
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
