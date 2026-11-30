package org.example.rakshaai

import java.io.File

/** Unit tests run with the module directory (app/) as the working directory. */
object TestSupport {
    val classifier: SMSClassifier by lazy {
        SMSClassifier(File("src/main/assets/sms_model.json").readText(Charsets.UTF_8))
    }

    val assessor: RiskAssessor by lazy { RiskAssessor(classifier::predict) }

    fun resourceLines(name: String): List<String>? =
        javaClass.classLoader!!.getResourceAsStream(name)
            ?.bufferedReader(Charsets.UTF_8)
            ?.readLines()
}
