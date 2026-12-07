package dev.planetarium.sky.plugin.vocab.fsrs

// 由 research/vectors_to_kotlin.py 自动生成，来源：py-fsrs 6.3.3 (open-spaced-repetition/py-fsrs, MIT)。请勿手工修改。
@Suppress("LargeClass", "LongMethod")
internal object FsrsConformanceVectors {
    data class Step(
        val rating: String,
        val reviewTimeMs: Long,
        val stateBefore: String,
        val retrievabilityBefore: Double?,
        val stateAfter: String,
        val stepAfter: Int?,
        val stability: Double,
        val difficulty: Double,
        val intervalMs: Long,
        val dueMs: Long,
    )

    data class Scenario(
        val name: String,
        val parameters: List<Double>,
        val desiredRetention: Double,
        val learningStepsSeconds: List<Long>,
        val relearningStepsSeconds: List<Long>,
        val maximumInterval: Int,
        val steps: List<Step>,
    )

    data class FuzzBound(val intervalDays: Int, val minDays: Int, val maxDays: Int)

    const val BASE_TIME_MS: Long = 1669725000000L

    val fuzzBounds: List<FuzzBound> = listOf(
        FuzzBound(1, 1, 1),
        FuzzBound(2, 2, 2),
        FuzzBound(3, 2, 4),
        FuzzBound(4, 3, 5),
        FuzzBound(5, 4, 6),
        FuzzBound(6, 4, 8),
        FuzzBound(7, 5, 9),
        FuzzBound(8, 6, 10),
        FuzzBound(10, 8, 12),
        FuzzBound(15, 13, 17),
        FuzzBound(19, 16, 22),
        FuzzBound(20, 17, 23),
        FuzzBound(21, 18, 24),
        FuzzBound(50, 46, 54),
        FuzzBound(100, 93, 107),
        FuzzBound(365, 345, 385),
        FuzzBound(1000, 948, 1052),
        FuzzBound(36499, 34672, 36500),
        FuzzBound(36500, 34673, 36500),
    )

    private val scenario00 = Scenario(
        name = "canonical_good6_again2_good5_reviewed_at_due",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "LEARNING", 1, 2.3065, 2.118103970459016, 600000L, 1669725600000L),
            Step("good", 1669725600000L, "LEARNING", 1.0, "REVIEW", null, 2.3065, 2.111214235785395, 172800000L, 1669898400000L),
            Step("good", 1669898400000L, "REVIEW", 0.9094932559773545, "REVIEW", null, 10.971048263078135, 2.1043313908464483, 950400000L, 1670848800000L),
            Step("good", 1670848800000L, "REVIEW", 0.8998188390602377, "REVIEW", null, 46.316858440073425, 2.0974554287524403, 3974400000L, 1674823200000L),
            Step("good", 1674823200000L, "REVIEW", 0.9004709139017502, "REVIEW", null, 162.99981577472244, 2.0905863426205262, 14083200000L, 1688906400000L),
            Step("good", 1688906400000L, "REVIEW", 0.899999922352538, "REVIEW", null, 497.8765551245907, 2.083724125574744, 43027200000L, 1731933600000L),
            Step("again", 1731933600000L, "REVIEW", 0.8999829672046629, "RELEARNING", 0, 6.890412507565338, 7.383202320049203, 600000L, 1731934200000L),
            Step("again", 1731934200000L, "RELEARNING", 1.0, "RELEARNING", 0, 2.154598374301973, 9.125104766121234, 600000L, 1731934800000L),
            Step("good", 1731934800000L, "RELEARNING", 1.0, "REVIEW", null, 2.154598374301973, 9.11120803065195, 172800000L, 1732107600000L),
            Step("good", 1732107600000L, "REVIEW", 0.9050332123469057, "REVIEW", null, 3.9831233795187773, 9.097325191918136, 345600000L, 1732453200000L),
            Step("good", 1732453200000L, "REVIEW", 0.8997092619987734, "REVIEW", null, 7.236254476883319, 9.083456236023055, 604800000L, 1733058000000L),
            Step("good", 1733058000000L, "REVIEW", 0.902264178747978, "REVIEW", null, 12.483043578674472, 9.06960114908387, 1036800000L, 1734094800000L),
            Step("good", 1734094800000L, "REVIEW", 0.902688265666607, "REVIEW", null, 20.77035728499242, 9.055759917231622, 1814400000L, 1735909200000L),
        ),
    )

    private val scenario01 = Scenario(
        name = "memo_state_again_good_x5_fixed_elapsed",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("again", 1669725000000L, "LEARNING", null, "LEARNING", 0, 0.212, 6.4133, 60000L, 1669725060000L),
            Step("good", 1669725000000L, "LEARNING", 1.0, "LEARNING", 1, 0.24668918777567272, 6.402115069296838, 600000L, 1669725600000L),
            Step("good", 1669811400000L, "LEARNING", 0.7808502770196439, "REVIEW", null, 2.021477251638192, 6.3909413235243795, 172800000L, 1669984200000L),
            Step("good", 1670070600000L, "REVIEW", 0.8706766387290052, "REVIEW", null, 7.863698841006282, 6.379778751497693, 691200000L, 1670761800000L),
            Step("good", 1670761800000L, "REVIEW", 0.8988150628247803, "REVIEW", null, 21.917713153152434, 6.368627342043034, 1900800000L, 1672662600000L),
            Step("good", 1672576200000L, "REVIEW", 0.902911513863123, "REVIEW", null, 53.626902917141365, 6.357487083997829, 4665600000L, 1677241800000L),
        ),
    )

    private val scenario02 = Scenario(
        name = "learning_ladder_again_hard_good_good",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("again", 1669725000000L, "LEARNING", null, "LEARNING", 0, 0.212, 6.4133, 60000L, 1669725060000L),
            Step("hard", 1669725060000L, "LEARNING", 1.0, "LEARNING", 0, 0.212, 7.604209769076838, 330000L, 1669725390000L),
            Step("good", 1669725360000L, "LEARNING", 1.0, "LEARNING", 1, 0.24668918777567272, 7.5918339286046, 600000L, 1669725960000L),
            Step("good", 1669725960000L, "LEARNING", 1.0, "REVIEW", null, 0.2842063592758949, 7.579470463972833, 86400000L, 1669812360000L),
        ),
    )

    private val scenario03 = Scenario(
        name = "new_card_easy_graduates",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("easy", 1669725000000L, "LEARNING", null, "REVIEW", null, 8.2956, 1.0, 691200000L, 1670416200000L),
        ),
    )

    private val scenario04 = Scenario(
        name = "review_then_lapse_relearn",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "LEARNING", 1, 2.3065, 2.118103970459016, 600000L, 1669725600000L),
            Step("good", 1669725600000L, "LEARNING", 1.0, "REVIEW", null, 2.3065, 2.111214235785395, 172800000L, 1669898400000L),
            Step("good", 1669898400000L, "REVIEW", 0.9094932559773545, "REVIEW", null, 10.971048263078135, 2.1043313908464483, 950400000L, 1670848800000L),
            Step("again", 1670848800000L, "REVIEW", 0.8998188390602377, "RELEARNING", 0, 1.53901253028147, 7.389975788014609, 600000L, 1670849400000L),
            Step("good", 1670849400000L, "RELEARNING", 1.0, "REVIEW", null, 1.5718415897918614, 7.377814181523433, 172800000L, 1671022200000L),
            Step("good", 1671022200000L, "REVIEW", 0.8826150061022244, "REVIEW", null, 4.934768723890772, 7.365664736638748, 432000000L, 1671454200000L),
        ),
    )

    private val scenario05 = Scenario(
        name = "mature_card_branch_again",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "LEARNING", 1, 2.3065, 2.118103970459016, 600000L, 1669725600000L),
            Step("good", 1669725600000L, "LEARNING", 1.0, "REVIEW", null, 2.3065, 2.111214235785395, 172800000L, 1669898400000L),
            Step("good", 1669898400000L, "REVIEW", 0.9094932559773545, "REVIEW", null, 10.971048263078135, 2.1043313908464483, 950400000L, 1670848800000L),
            Step("good", 1670848800000L, "REVIEW", 0.8998188390602377, "REVIEW", null, 46.316858440073425, 2.0974554287524403, 3974400000L, 1674823200000L),
            Step("good", 1674823200000L, "REVIEW", 0.9004709139017502, "REVIEW", null, 162.99981577472244, 2.0905863426205262, 14083200000L, 1688906400000L),
            Step("again", 1688906400000L, "REVIEW", 0.899999922352538, "RELEARNING", 0, 4.717952740242972, 7.385457884129076, 600000L, 1688907000000L),
        ),
    )

    private val scenario06 = Scenario(
        name = "mature_card_branch_hard",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "LEARNING", 1, 2.3065, 2.118103970459016, 600000L, 1669725600000L),
            Step("good", 1669725600000L, "LEARNING", 1.0, "REVIEW", null, 2.3065, 2.111214235785395, 172800000L, 1669898400000L),
            Step("good", 1669898400000L, "REVIEW", 0.9094932559773545, "REVIEW", null, 10.971048263078135, 2.1043313908464483, 950400000L, 1670848800000L),
            Step("good", 1670848800000L, "REVIEW", 0.8998188390602377, "REVIEW", null, 46.316858440073425, 2.0974554287524403, 3974400000L, 1674823200000L),
            Step("good", 1674823200000L, "REVIEW", 0.9004709139017502, "REVIEW", null, 162.99981577472244, 2.0905863426205262, 14083200000L, 1688906400000L),
            Step("hard", 1688906400000L, "REVIEW", 0.899999922352538, "REVIEW", null, 364.39468681973324, 4.73459100485191, 31449600000L, 1720356000000L),
        ),
    )

    private val scenario07 = Scenario(
        name = "mature_card_branch_good",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "LEARNING", 1, 2.3065, 2.118103970459016, 600000L, 1669725600000L),
            Step("good", 1669725600000L, "LEARNING", 1.0, "REVIEW", null, 2.3065, 2.111214235785395, 172800000L, 1669898400000L),
            Step("good", 1669898400000L, "REVIEW", 0.9094932559773545, "REVIEW", null, 10.971048263078135, 2.1043313908464483, 950400000L, 1670848800000L),
            Step("good", 1670848800000L, "REVIEW", 0.8998188390602377, "REVIEW", null, 46.316858440073425, 2.0974554287524403, 3974400000L, 1674823200000L),
            Step("good", 1674823200000L, "REVIEW", 0.9004709139017502, "REVIEW", null, 162.99981577472244, 2.0905863426205262, 14083200000L, 1688906400000L),
            Step("good", 1688906400000L, "REVIEW", 0.899999922352538, "REVIEW", null, 497.8765551245907, 2.083724125574744, 43027200000L, 1731933600000L),
        ),
    )

    private val scenario08 = Scenario(
        name = "mature_card_branch_easy",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "LEARNING", 1, 2.3065, 2.118103970459016, 600000L, 1669725600000L),
            Step("good", 1669725600000L, "LEARNING", 1.0, "REVIEW", null, 2.3065, 2.111214235785395, 172800000L, 1669898400000L),
            Step("good", 1669898400000L, "REVIEW", 0.9094932559773545, "REVIEW", null, 10.971048263078135, 2.1043313908464483, 950400000L, 1670848800000L),
            Step("good", 1670848800000L, "REVIEW", 0.8998188390602377, "REVIEW", null, 46.316858440073425, 2.0974554287524403, 3974400000L, 1674823200000L),
            Step("good", 1674823200000L, "REVIEW", 0.9004709139017502, "REVIEW", null, 162.99981577472244, 2.0905863426205262, 14083200000L, 1688906400000L),
            Step("easy", 1688906400000L, "REVIEW", 0.899999922352538, "REVIEW", null, 790.1904609030908, 1.0, 68256000000L, 1757162400000L),
        ),
    )

    private val scenario09 = Scenario(
        name = "overdue_review_good_after_60d",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "LEARNING", 1, 2.3065, 2.118103970459016, 600000L, 1669725600000L),
            Step("good", 1669725600000L, "LEARNING", 1.0, "REVIEW", null, 2.3065, 2.111214235785395, 172800000L, 1669898400000L),
            Step("good", 1674909600000L, "REVIEW", 0.6032953317434893, "REVIEW", null, 45.375754334680934, 2.1043313908464483, 3888000000L, 1678797600000L),
        ),
    )

    private val scenario10 = Scenario(
        name = "same_day_second_review_hard",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "LEARNING", 1, 2.3065, 2.118103970459016, 600000L, 1669725600000L),
            Step("good", 1669725600000L, "LEARNING", 1.0, "REVIEW", null, 2.3065, 2.111214235785395, 172800000L, 1669898400000L),
            Step("hard", 1669727400000L, "REVIEW", 1.0, "REVIEW", null, 2.3065, 4.748284761594571, 172800000L, 1669900200000L),
        ),
    )

    private val scenario11 = Scenario(
        name = "relearning_again_again_good",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "LEARNING", 1, 2.3065, 2.118103970459016, 600000L, 1669725600000L),
            Step("good", 1669725600000L, "LEARNING", 1.0, "REVIEW", null, 2.3065, 2.111214235785395, 172800000L, 1669898400000L),
            Step("good", 1669898400000L, "REVIEW", 0.9094932559773545, "REVIEW", null, 10.971048263078135, 2.1043313908464483, 950400000L, 1670848800000L),
            Step("again", 1670848800000L, "REVIEW", 0.8998188390602377, "RELEARNING", 0, 1.53901253028147, 7.389975788014609, 600000L, 1670849400000L),
            Step("again", 1670849400000L, "RELEARNING", 1.0, "RELEARNING", 0, 0.531128080334255, 9.12733115898188, 600000L, 1670850000000L),
            Step("again", 1670850000000L, "RELEARNING", 1.0, "RELEARNING", 0, 0.1965888093099247, 9.698388055402301, 600000L, 1670850600000L),
            Step("good", 1670850600000L, "RELEARNING", 1.0, "REVIEW", null, 0.2298951332109877, 9.683918036643735, 86400000L, 1670937000000L),
        ),
    )

    private val scenario12 = Scenario(
        name = "relearning_reviewed_a_day_late_uses_long_term_formula",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("easy", 1669725000000L, "LEARNING", null, "REVIEW", null, 8.2956, 1.0, 691200000L, 1670416200000L),
            Step("again", 1670416200000L, "REVIEW", 0.9024733005284542, "RELEARNING", 0, 1.3886324609821161, 7.0269895692968385, 600000L, 1670416800000L),
            Step("good", 1670502600000L, "RELEARNING", 0.9209363733716734, "REVIEW", null, 3.594938000169363, 7.0151909490243805, 345600000L, 1670848200000L),
        ),
    )

    private val scenario13 = Scenario(
        name = "no_steps_good_again_good",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(),
        relearningStepsSeconds = listOf(),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "REVIEW", null, 2.3065, 2.118103970459016, 172800000L, 1669897800000L),
            Step("again", 1669897800000L, "REVIEW", 0.9094932559773545, "REVIEW", null, 0.6075801062519337, 7.394502741279718, 86400000L, 1669984200000L),
            Step("good", 1669984200000L, "REVIEW", 0.8623103828079355, "REVIEW", null, 2.4004040500172708, 7.382336607835277, 172800000L, 1670157000000L),
        ),
    )

    private val scenario14 = Scenario(
        name = "single_step_ladders_hard_rule",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(180L),
        relearningStepsSeconds = listOf(300L),
        maximumInterval = 36500,
        steps = listOf(
            Step("hard", 1669725000000L, "LEARNING", null, "LEARNING", 0, 1.2931, 5.112170705601056, 270000L, 1669725270000L),
            Step("good", 1669725270000L, "LEARNING", 1.0, "REVIEW", null, 1.3358997622047517, 5.102286904192293, 86400000L, 1669811670000L),
            Step("good", 1669811670000L, "REVIEW", 0.9186382525853547, "REVIEW", null, 4.602246321894656, 5.0924129865849395, 432000000L, 1670243670000L),
            Step("again", 1670243670000L, "REVIEW", 0.8942046636987337, "RELEARNING", 0, 0.9158271143253489, 8.372137889578998, 300000L, 1670243970000L),
            Step("hard", 1670243790000L, "RELEARNING", 1.0, "RELEARNING", 0, 0.9158271143253489, 8.90457764202503, 450000L, 1670244240000L),
            Step("good", 1670244090000L, "RELEARNING", 1.0, "REVIEW", null, 0.9678617413143165, 8.890901433679844, 86400000L, 1670330490000L),
        ),
    )

    private val scenario15 = Scenario(
        name = "retention_0_8_good_x5",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.8,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("good", 1669725000000L, "LEARNING", null, "LEARNING", 1, 2.3065, 2.118103970459016, 600000L, 1669725600000L),
            Step("good", 1669725600000L, "LEARNING", 1.0, "REVIEW", null, 2.3065, 2.111214235785395, 691200000L, 1670416800000L),
            Step("good", 1670416800000L, "REVIEW", 0.7957472810181505, "REVIEW", null, 22.784052475942136, 2.1043313908464483, 6566400000L, 1676983200000L),
            Step("good", 1676983200000L, "REVIEW", 0.7994408077668214, "REVIEW", null, 158.3022479501867, 2.0974554287524403, 45360000000L, 1722343200000L),
            Step("good", 1722343200000L, "REVIEW", 0.7999863220484225, "REVIEW", null, 838.5331867580056, 2.0905863426205262, 240278400000L, 1962621600000L),
        ),
    )

    private val scenario16 = Scenario(
        name = "maximum_interval_30_caps_growth",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 30,
        steps = listOf(
            Step("easy", 1669725000000L, "LEARNING", null, "REVIEW", null, 8.2956, 1.0, 691200000L, 1670416200000L),
            Step("easy", 1670416200000L, "REVIEW", 0.9024733005284542, "REVIEW", null, 65.62422616189994, 1.0, 2592000000L, 1673008200000L),
            Step("easy", 1673008200000L, "REVIEW", 0.9444999039520703, "REVIEW", null, 245.41909179849148, 1.0, 2592000000L, 1675600200000L),
            Step("easy", 1675600200000L, "REVIEW", 0.9826985195366048, "REVIEW", null, 411.1260124170842, 1.0, 2592000000L, 1678192200000L),
            Step("easy", 1678192200000L, "REVIEW", 0.9894023641890721, "REVIEW", null, 566.7378338594505, 1.0, 2592000000L, 1680784200000L),
            Step("easy", 1680784200000L, "REVIEW", 0.9922289851966077, "REVIEW", null, 715.675367986989, 1.0, 2592000000L, 1683376200000L),
        ),
    )

    private val scenario17 = Scenario(
        name = "ten_easy_in_a_row_difficulty_floor",
        parameters = listOf(0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542),
        desiredRetention = 0.9,
        learningStepsSeconds = listOf(60L, 600L),
        relearningStepsSeconds = listOf(600L),
        maximumInterval = 36500,
        steps = listOf(
            Step("easy", 1669725000000L, "LEARNING", null, "REVIEW", null, 8.2956, 1.0, 691200000L, 1670416200000L),
            Step("easy", 1670416200000L, "REVIEW", 0.9024733005284542, "REVIEW", null, 65.62422616189994, 1.0, 5702400000L, 1676118600000L),
            Step("easy", 1676118600000L, "REVIEW", 0.899607248317662, "REVIEW", null, 396.7750233497581, 1.0, 34300800000L, 1710419400000L),
            Step("easy", 1710419400000L, "REVIEW", 0.899961051738456, "REVIEW", null, 1874.9169554074524, 1.0, 162000000000L, 1872419400000L),
            Step("easy", 1872419400000L, "REVIEW", 0.8999969570898693, "REVIEW", null, 7265.432894791257, 1.0, 627696000000L, 2500115400000L),
            Step("easy", 2500115400000L, "REVIEW", 0.9000040934883285, "REVIEW", null, 23932.922499822544, 1.0, 2067811200000L, 4567926600000L),
            Step("easy", 4567926600000L, "REVIEW", 0.8999997775297924, "REVIEW", null, 68949.18220077343, 1.0, 3153600000000L, 7721526600000L),
            Step("easy", 7721526600000L, "REVIEW", 0.9375729227681329, "REVIEW", null, 135806.9865065576, 1.0, 3153600000000L, 10875126600000L),
            Step("easy", 10875126600000L, "REVIEW", 0.9645795946710545, "REVIEW", null, 201827.87661845866, 1.0, 3153600000000L, 14028726600000L),
            Step("easy", 14028726600000L, "REVIEW", 0.9751459176449742, "REVIEW", null, 266005.83566347085, 1.0, 3153600000000L, 17182326600000L),
        ),
    )

    val scenarios: List<Scenario> = listOf(scenario00, scenario01, scenario02, scenario03, scenario04, scenario05, scenario06, scenario07, scenario08, scenario09, scenario10, scenario11, scenario12, scenario13, scenario14, scenario15, scenario16, scenario17)
}
