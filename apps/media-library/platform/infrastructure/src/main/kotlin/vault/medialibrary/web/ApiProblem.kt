package vault.medialibrary.web

import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import java.net.URI

/** Supply a stable type and a public detail. Provider bodies and diagnostic exceptions stay private. */
fun apiProblem(status: HttpStatus, type: String, detail: String): ProblemDetail =
    ProblemDetail.forStatusAndDetail(status, detail).apply {
        this.type = URI.create("urn:media-library:$type")
    }
