package app.ledgerline.hub

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenNumbersTest {
    private fun say(text: String, expected: String) = assertEquals(expected, SpokenNumbers.of(text))

    @Test fun money() {
        say("You have \u20b9381.26 left today.", "You have three hundred eighty-one rupees and twenty-six paise left today.")
        say("You spent \u20b91,250, \u20b91 more.", "You spent one thousand two hundred fifty rupees, one rupee more.")
        say("Rent is \u20b91,20,000.", "Rent is one lakh twenty thousand rupees.")
        say("Rs. 500 or \u20b91.5 lakh", "five hundred rupees or one point five lakh rupees")
        say("-\u20b940 and \u20b90.50", "minus forty rupees and fifty paise")
        say("\u20b92,50,00,000.00", "two crore fifty lakh rupees")
        say("You spent 2,340 rupees on food.", "You spent two thousand three hundred forty rupees on food.")
    }

    @Test fun datesTimesAndPercentages() {
        say("Due on 15 Aug 2027, before 1 Jan.", "Due on fifteenth August twenty twenty-seven, before first January.")
        say("The 21st at 9:05 PM or 6:00 pm", "The twenty-first at nine oh five PM or six pm")
        say("That is 50% of it, up 2.5%, 12 days to go", "That is fifty percent of it, up two point five percent, twelve days to go")
    }

    @Test fun leavesTheRestAlone() {
        say("Account XX1234 may change, A2 paper.", "Account XX1234 may change, A2 paper.")
        say("9876543210", "nine eight seven six five four three two one zero")
        val hindi = "\u0906\u091c \u20b9381 \u092c\u091a\u0947 \u0939\u0948\u0902"
        say(hindi, "\u0906\u091c three hundred eighty-one rupees \u092c\u091a\u0947 \u0939\u0948\u0902")
        say("\u20b92.5k, \u20b930k and \u20b91.2L", "two thousand five hundred rupees, thirty thousand rupees and one point two lakh rupees")
        say("", "")
    }
}
