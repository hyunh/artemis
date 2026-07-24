package hyunh.artemis

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform