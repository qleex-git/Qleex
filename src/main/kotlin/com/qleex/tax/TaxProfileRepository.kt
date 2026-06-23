package com.qleex.tax

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface TaxProfileRepository : JpaRepository<TaxProfile, UUID>
