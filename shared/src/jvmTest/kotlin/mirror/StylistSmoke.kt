package mirror

fun main() {
    val planner = StylistPlanner()
    val first = planner.interpret("Office outfit under $100", "", 150, "")
    check(first.keywords == "blazer" && first.budget == 100)
    val cheaper = planner.interpret("Something cheaper", first.keywords, first.budget, first.color)
    check(cheaper.keywords == "blazer" && cheaper.budget == 80)
    val navy = planner.interpret("Try navy", cheaper.keywords, cheaper.budget, cheaper.color)
    check(navy.color == "navy" && navy.keywords == "blazer" && navy.budget == 80)
    check(planner.interpret("any color", navy.keywords, navy.budget, navy.color).color == "")
    check(planner.interpret("dress under $50", "", 150, "").keywords == "dress")
    println("Stylist interpretation checks passed")
}
