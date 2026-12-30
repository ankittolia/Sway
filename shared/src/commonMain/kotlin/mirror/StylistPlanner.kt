package mirror

data class StylistPlan(val keywords: String, val budget: Int, val color: String, val suggestion: String)
class StylistPlanner {
    fun interpret(message: String, previousKeywords: String, previousBudget: Int, previousColor: String): StylistPlan {
        val input = message.trim().take(300).lowercase()
        val price = Regex("""(?:under|below|up to|budget(?: of)?|max(?:imum)?)\s*\$?\s*(\d{1,5})(?!\d)|\$(\d{1,5})(?!\d)""").find(input)
        val explicit = price?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toIntOrNull()?.takeIf { it in 1..99999 }
        val cheaper = Regex("""\b(cheaper|less expensive|lower budget)\b""").containsMatchIn(input)
        val budget = explicit ?: if (cheaper) (previousBudget * 4 / 5).coerceAtLeast(1) else previousBudget.coerceIn(1,99999)
        val colors = listOf("navy","black","white","blue","green","red","pink","beige","brown","gray","grey","olive","cream","purple","yellow")
        val color = colors.firstOrNull { Regex("\\b" + it + "\\b").containsMatchIn(input) } ?: if (input.contains("any color")) "" else previousColor
        val occasion = when {
            input.contains("office") || input.contains("interview") -> "office"
            input.contains("date") || input.contains("dinner") -> "dinner"
            input.contains("vacation") || input.contains("beach") -> "vacation"
            input.contains("party") -> "party"
            input.contains("weekend") || input.contains("casual") -> "casual"
            else -> ""
        }
        val garments = listOf("jacket","blazer","shirt","t-shirt","pants","trousers","jeans","dress","skirt","sweater","shorts","coat")
        val garment = garments.firstOrNull { Regex("\\b" + it + "s?\\b").containsMatchIn(input) }
        val keywords = garment ?: when(occasion) {
            "office" -> "blazer"
            "dinner" -> "shirt"
            "vacation" -> "linen shirt"
            "party" -> "jacket"
            "casual" -> "t-shirt"
            else -> if (cheaper || explicit != null || color != previousColor || input.contains("different color")) previousKeywords else input.take(100)
        }
        val suggestion = when(occasion) {
            "office" -> "Pair a blazer with tailored trousers."
            "dinner" -> "Pair a polished shirt with dark trousers."
            "vacation" -> "Pair a linen shirt with lightweight shorts."
            "party" -> "Pair a statement jacket with simple trousers."
            "casual" -> "Pair a relaxed T-shirt with jeans."
            else -> "Explore matching pieces and save favorites to build an outfit."
        }
        return StylistPlan(keywords.ifBlank { "clothing" },budget,color,suggestion)
    }
}
