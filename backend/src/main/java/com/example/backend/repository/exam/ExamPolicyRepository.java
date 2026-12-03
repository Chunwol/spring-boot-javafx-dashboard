package com.example.backend.repository.exam;

import com.example.backend.model.exam.ExamPolicy;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ExamPolicyRepository extends JpaRepository<ExamPolicy, Long> {
}
