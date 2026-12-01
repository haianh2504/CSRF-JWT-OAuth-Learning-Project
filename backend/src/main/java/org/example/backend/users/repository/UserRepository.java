package org.example.backend.users.repository;

import org.example.backend.users.entity.UserEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

/** Repository truy vấn email chuẩn hóa và lưu account vào PostgreSQL. */
public interface UserRepository extends JpaRepository<UserEntity, UUID> {

    /** Kiểm tra email chuẩn hóa đã tồn tại trước khi tạo account. */
    boolean existsByEmailNormalized(String emailNormalized);

    /** Lấy account theo email chuẩn hóa cho luồng xác thực. */
    Optional<UserEntity> findByEmailNormalized(String emailNormalized);
}
