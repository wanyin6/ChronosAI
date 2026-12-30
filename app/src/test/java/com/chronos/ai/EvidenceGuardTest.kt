package com.chronos.ai

import com.chronos.ai.school.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class EvidenceGuardTest {
    private val policy = LearningEvidencePolicy
    private val today = LocalDate.of(2026, 5, 28)
    private val a = LearningMaterial("a", "g", "考试院", "PUBLIC_WEB", "a", "a", "https://cet.neea.edu.cn/1",
        host = "cet.neea.edu.cn", contentHash = "A", sourceTier = policy.tier("cet.neea.edu.cn", true), publishedDate = "2026-05-10")
    private val b = a.copy(id = "b", host = "uni.edu.cn", sourceUrl = "https://uni.edu.cn/page", contentHash = "B", sourceTier = "EDUCATION_DOMAIN_CLUE")
    private val excerpts = mapOf("a" to "四级考试安排在2026年6月13日举行", "b" to "2026-06-13 为四级考试日期")
    private val finding = EvidenceFinding("四级考试日期", listOf("a", "b"), true, quotes = excerpts)
    private fun assess(rows: List<LearningMaterial> = listOf(a, b), claim: EvidenceFinding = finding): EvidenceReview =
        policy.normalize(EvidenceReview("CONVERGENT", "", listOf(claim)), rows, "四级考试", excerpts, today)

    @Test fun dateRequiresExactQuotesFreshIndependentSitesAndAProvider() {
        val response = GoalCoachResponse(ready = true, title = "大学英语四级", targetDate = "2026-06-13")
        val result = LearningResearchResult(listOf(a, b), "", assess())
        assertEquals(policy.CORROBORATED, result.review?.status)
        assertTrue(policy.canUseDeadline(response, "下次四级", result))
        assertFalse(policy.canUseDeadline(response.copy(targetDate = "2026-06-12"), "下次四级", result))
        assertFalse(policy.canUseDeadline(response, "下次四级", null))
        assertTrue(policy.canUseDeadline(response, "按6月13日准备四级", null))
        assertFalse(policy.canUseDeadline(response, "下次四级", result.copy(materials = listOf(a.copy(sourceTier = "INDEPENDENT_DOMAIN"), b))))
        assertFalse(policy.canUseDeadline(response.copy(targetDate = null), "下次四级", result))
    }

    @Test fun unverifiableQuotesReprintsSnippetsAndOtherSubdomainsDontCorroborate() {
        assertNotEquals(policy.CORROBORATED, assess(claim = finding.copy(quotes = emptyMap())).status)
        assertNotEquals(policy.CORROBORATED, assess(claim = finding.copy(quotes = excerpts + ("a" to "四级考试安排在2026年7月18日举行"))).status)
        assertNotEquals(policy.CORROBORATED, assess(listOf(a, b.copy(contentHash = a.contentHash))).status)
        assertNotEquals(policy.CORROBORATED, assess(listOf(a, b.copy(state = "PARTIAL", sourceTier = "SEARCH_SNIPPET"))).status)
        assertNotEquals(policy.CORROBORATED, assess(listOf(a, b.copy(host = "www.neea.edu.cn", sourceUrl = "https://www.neea.edu.cn/a"))).status)
        assertNotEquals(policy.CORROBORATED, assess(listOf(a, b.copy(publishedDate = null))).status)
        assertEquals(policy.STALE, assess(listOf(a, b.copy(publishedDate = "2023-01-01"))).status)
    }

    @Test fun deadlineBelongsToThisExamAndLatestInstruction() {
        val proposed = GoalCoachResponse(ready = true, title = "大学英语六级", targetDate = "2026-06-13")
        val result = LearningResearchResult(listOf(a, b), "", assess())
        assertFalse(policy.canUseDeadline(proposed, "下次六级", result))
        assertFalse(policy.canUseDeadline(proposed, "四、六级报名日期 6 月 13 日，参加下一场考试", null))
        assertTrue(policy.canUseDeadline(proposed, "目标改为 6 月 13 日", null))
        assertFalse(policy.canUseDeadline(proposed, "先定6月13日\n改成6月20日", null))
        assertFalse(policy.canUseDeadline(proposed.copy(targetDate = null), "下一场四六级", null))
        assertTrue(policy.isTimeSensitive("大学英语四级"))
        assertFalse(policy.isTimeSensitive("Kotlin by example"))
    }

    @Test fun conflictInEvidenceOverridesAnOptimisticHeadline() {
        val opposed = finding.copy(agrees = false)
        val result = policy.normalize(EvidenceReview("CONVERGENT", "", listOf(finding, opposed)),
            listOf(a, b), "下一场四级", excerpts, today)
        assertEquals(policy.CONFLICT, result.status)
        assertEquals(listOf(opposed), result.findings)
    }

    @Test fun datesMetadataAndLocalContextExcludeUnaffiliatedFilesAndExternalInstructions() {
        assertEquals("2026-05-03", policy.publishedDate("<span>发布时间：</span>2026年5月3日。考试于2026年6月13日举行"))
        assertNull(policy.publishedDate("考试于2026年6月13日举行"))
        val hit = LearningSourceHit("private-id", "某人身份证明.pdf", "第 2 页", "课程需要理解函数映射", 4.0)
        val hits = listOf(hit, hit.copy(locator = "第 3 页", excerpt = "不同输入对应不同输出"),
            hit.copy(materialId = "b", sourceTier = "SEARCH_SNIPPET", excerpt = "未抓取摘要"))
        val prompt = LearningRetrieval.excerpts(hits + hits, 20000)
        assertEquals(2, prompt.hits.size)
        assertTrue(prompt.text.contains("S1 · 第 2 页") && prompt.text.contains("S2 · 第 3 页"))
        assertFalse(prompt.text.contains("private-id") || prompt.text.contains("身份证明") || prompt.text.contains("未抓取摘要"))
        assertTrue(LearningRetrieval.excerpts(hits, 70).hits.isEmpty())
        val many = (0..40).map { hit.copy(excerpt = "$it" + "a".repeat(1000)) }
        assertTrue(LearningRetrieval.excerpts(many, 20_000).text.length <= 5500)
    }

    @Test fun classroomRejectsMissingRubricAndTrivialNumberSubstitutions() {
        val lesson = sampleLesson()
        assertTrue(LearningQualityGate.validateLesson(lesson, false).isSuccess)
        assertTrue(LearningQualityGate.validateLesson(lesson.copy(rubric = ""), false).isFailure)
        assertTrue(LearningQualityGate.validateLesson(lesson.copy(expectedAnswer = ""), false).isFailure)
        assertTrue(LearningQualityGate.validateLesson(lesson.copy(recallQuestion = "求2个数的和？", transferQuestion = "求 3 个数的和。"), false).isFailure)
    }
}
