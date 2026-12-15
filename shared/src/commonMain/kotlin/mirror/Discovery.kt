package mirror

enum class Vote { PASS, LIKE, LOVE }
data class Product(val id: String, val title: String, val tags: Set<String>, val cents: Int)
data class Feedback(val product: Product, val vote: Vote)
class Discovery {
    private val history = mutableListOf<Feedback>()
    fun record(product: Product, vote: Vote) { history.removeAll { it.product.id == product.id }; history.add(Feedback(product, vote)) }
    fun snapshot(): String = history.joinToString(";") { "${it.product.id}:${it.vote.name}" }
    fun restore(encoded: String, catalog: List<Product>) {
        history.clear()
        encoded.split(";").forEach { entry ->
            val parts = entry.split(":")
            if (parts.size == 2) {
                val product = catalog.firstOrNull { it.id == parts[0] }
                val vote = Vote.entries.firstOrNull { it.name == parts[1] }
                if (product != null && vote != null) record(product, vote)
            }
        }
    }
    fun undo() { if (history.isNotEmpty()) history.removeAt(history.lastIndex) }
    fun saved(): List<Product> = history.filter { it.vote != Vote.PASS }.map { it.product }
    fun rank(products: List<Product>, budgetCents: Int): List<Product> {
        val weights = mutableMapOf<String, Int>()
        history.forEach { entry -> entry.product.tags.forEach { tag -> weights[tag] = (weights[tag] ?: 0) + when(entry.vote) { Vote.PASS -> -1; Vote.LIKE -> 2; Vote.LOVE -> 3 } } }
        val seen = history.map { it.product.id }.toSet()
        return products.filter { it.id !in seen && it.cents <= budgetCents }.sortedByDescending { p -> p.tags.sumOf { weights[it] ?: 0 } }
    }
}
