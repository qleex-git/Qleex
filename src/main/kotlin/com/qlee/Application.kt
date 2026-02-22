package com.qlee

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication
@EnableScheduling
class QleeApplication

fun main(args: Array<String>) {
    runApplication<QleeApplication>(*args)
}
