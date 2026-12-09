rootProject.name = "ShoppingCart"

include("domain", "repository", "services", "http", "server")

project(":domain").projectDir = file("modules/domain")
project(":repository").projectDir = file("modules/repository")
project(":services").projectDir = file("modules/services")
project(":http").projectDir = file("modules/http")
project(":server").projectDir = file("modules/server")
