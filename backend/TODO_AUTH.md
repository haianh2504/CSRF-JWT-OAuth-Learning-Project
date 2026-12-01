# Auth follow-up

## Make logout Redis operation atomic

`SessionDenylistService.revokeSession` hiện vẫn thực hiện `GET` session metadata, `SET` denylist và `DEL` session bằng các Redis command riêng. Ngày mai thay flow này bằng một Redis Lua script để đọc expiry, ghi denylist và xóa metadata trong một atomic operation; không chỉ thêm `@Transactional`.

Khi triển khai refresh rotation, dùng cùng nguyên tắc để atomically consume refresh token cũ, tạo token mới, cập nhật session và xử lý replay của token family.
