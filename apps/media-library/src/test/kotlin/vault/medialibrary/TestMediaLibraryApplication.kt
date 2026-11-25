package vault.medialibrary

import org.springframework.boot.fromApplication
import org.springframework.boot.with

fun main(args: Array<String>) {
    fromApplication<MediaLibraryApplication>().with(TestcontainersConfiguration::class).run(*args)
}
