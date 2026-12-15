package mirror

class Session {
    private val discovery = Discovery()
    private val catalog = listOf(
        Product("olive", "Olive bomber", setOf("olive", "casual"), 8990),
        Product("navy", "Navy tailored jacket", setOf("navy", "tailored"), 11999),
        Product("linen", "Cream linen shirt", setOf("cream", "casual"), 3990),
        Product("sand", "Sand chinos", setOf("cream", "tailored"), 5990),
        Product("forest", "Forest overshirt", setOf("olive", "casual"), 6990)
    )
    var budgetCents = 15000
        private set
    fun updateBudget(cents: Int) { budgetCents = cents.coerceAtLeast(0) }
    var category = "All"
        private set
    fun updateCategory(value: String) { category = if (value in listOf("All", "Jackets", "Shirts", "Pants")) value else "All" }
    private fun matches(p: Product): Boolean = when(category) {
        "Jackets" -> p.id in listOf("olive", "navy", "forest")
        "Shirts" -> p.id == "linen"
        "Pants" -> p.id == "sand"
        else -> true
    }
    fun current(): Product? = discovery.rank(catalog.filter(::matches), budgetCents).firstOrNull()
    fun snapshot(): String = "1|$budgetCents|$category|${discovery.snapshot()}"
    fun restore(value: String) {
        val fields = value.split('|', limit = 4)
        if (fields.size != 4 || fields[0] != "1") return
        updateBudget(fields[1].toIntOrNull() ?: 15000)
        updateCategory(fields[2])
        discovery.restore(fields[3], catalog)
    }
    fun reset() { updateBudget(15000); updateCategory("All"); discovery.restore("", catalog) }
    fun vote(vote: Vote) { current()?.let { discovery.record(it, vote) } }
    fun undo() = discovery.undo()
    fun saved(): List<Product> = discovery.saved()
    fun savedCount(): Int = saved().size
    fun savedTitles(): String = saved().joinToString("\n") { it.title }
}
