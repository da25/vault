package vault.medialibrary.media

import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RequestMapping
import vault.medialibrary.jooq.tables.daos.MediaDao
import vault.medialibrary.jooq.tables.pojos.Media

@RestController
@RequestMapping("/media")
class MediaController(
    private val mediaDao: MediaDao
) {
    @GetMapping
    fun list(): List<Media> = mediaDao.findAll()
}
