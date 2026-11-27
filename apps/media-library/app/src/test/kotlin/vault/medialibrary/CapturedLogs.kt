package vault.medialibrary

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

internal fun withCapturedLogs(loggerName: String, test: (List<ILoggingEvent>) -> Unit) {
    val logger = LoggerFactory.getLogger(loggerName) as Logger
    val previousLevel = logger.level
    val appender = ListAppender<ILoggingEvent>().apply { start() }
    logger.level = Level.INFO
    logger.addAppender(appender)
    try {
        test(appender.list)
    } finally {
        logger.detachAppender(appender)
        appender.stop()
        logger.level = previousLevel
    }
}
