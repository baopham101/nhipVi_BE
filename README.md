# Tài khoản Nhịp Ví

Ứng dụng hoạt động ngoại tuyến khi chưa cấu hình đăng nhập. Đăng nhập quản lý quyền sử dụng theo tài khoản. Sổ SQLite vẫn nằm trên máy, kể cả khi đăng xuất, đổi tài khoản hoặc xóa tài khoản máy chủ. Không dùng việc đổi tài khoản để chia sẻ máy giữa những người cần sổ riêng.

## 1. Cấu hình Google

1. Mở [Google Cloud Console](https://console.cloud.google.com/), tạo hoặc chọn dự án dành cho Nhịp Ví.
2. Trong [Google Auth Platform](https://console.cloud.google.com/auth/overview), vào **Branding**. Điền tên Nhịp Ví, email hỗ trợ và URL chính sách khi đã cập nhật. Trong **Audience**, chọn **External** cho tài khoản Gmail cá nhân. Giữ chế độ thử nghiệm và thêm địa chỉ Google dùng thử vào **Test users**. Trong **Data Access**, chỉ dùng thông tin đăng nhập cơ bản OpenID, email và hồ sơ. Ứng dụng không cần quyền Drive hoặc Gmail.
3. Vào [Clients](https://console.cloud.google.com/auth/clients) → **Create client** → **Web application**. Đặt tên Nhịp Ví API. Sao chép **Client ID** kết thúc bằng `.apps.googleusercontent.com`. Dùng cùng mã này cho ứng dụng và máy chủ. Không đưa Client secret vào ứng dụng. Luồng đăng nhập native này không cần URL chuyển hướng web.
4. Trong cùng dự án, tạo thêm client **Android** với package `com.nhipvi.app`. Mở Play Console → Nhịp Ví → **App integrity** → **App signing**, sao chép SHA-1 của **App signing key certificate** để nhập cho client Android. Khóa tải AAB là chứng thư khác. [Google hướng dẫn lấy SHA-1](https://developers.google.com/android/guides/client-auth).
5. Để dùng máy ảo qua `npm run android`, tạo thêm client Android với package `com.oceanfinance.smoketest`. Trong thư mục android chạy `.\gradlew.bat :app:signingReport`, lấy SHA-1 của biến thể release máy ảo. Dùng dự án OAuth và máy chủ riêng cho thử nghiệm nếu có thể. Không dùng khóa thử để ký bản Play.
6. Với iOS, đăng ký client iOS bằng Bundle ID đã chốt trên Apple Developer, đặt cùng Bundle ID trong cấu hình Expo và điền biến iOS bên dưới. Plugin tự tạo URL scheme đảo ngược. Cần build native mới và kiểm tra trên iOS trước phát hành.

## 2. Máy chủ Spring Boot và PostgreSQL

Dùng JDK 21 hoặc 25, Gradle Wrapper có trong thư mục này. Chạy trên Windows từ thư mục backend.

```powershell
.\gradlew.bat test installDist
```

Kiểm thử chạy bằng H2 ở chế độ PostgreSQL với người dùng giả lập. Để chạy dịch vụ thật, tạo cơ sở dữ liệu PostgreSQL riêng và tài khoản ứng dụng. Cấu hình biến môi trường trên máy chủ bằng trình quản lý bí mật của nền tảng.

| Biến | Giá trị |
|---|---|
| GOOGLE_WEB_CLIENT_ID | Client ID loại Web ở bước 3 |
| JDBC_DATABASE_URL | jdbc:postgresql://HOST:5432/nhipvi?sslmode=verify-full |
| DB_USER | Tài khoản PostgreSQL cho dịch vụ |
| DB_PASSWORD | Mật khẩu cơ sở dữ liệu |
| SERVER_ADDRESS | Mặc định 127.0.0.1, trong container là 0.0.0.0 |
| PORT | Mặc định 8080 |

Khi đã đặt biến, chạy `.\gradlew.bat run` hoặc triển khai Dockerfile từ thư mục gốc của repo nhipVi_BE. Trên Render, để trống Root Directory và dùng `./Dockerfile`. Đặt dịch vụ sau HTTPS, chỉ cho phép proxy truy cập cổng ứng dụng, tắt ghi log tiêu đề Authorization và đặt giới hạn tần suất ở proxy. Máy chủ cần kết nối HTTPS ra ngoài để lấy khóa công khai của Google. Không công khai cổng PostgreSQL.

Lần đầu chạy, ứng dụng tạo ba bảng từ `src/main/resources/schema.sql`. Khi triển khai thật, chủ cơ sở dữ liệu nên chạy tệp trước và đặt `SPRING_SQL_INIT_MODE=never` cho dịch vụ. Chỉ cấp quyền SELECT, INSERT, DELETE trên nv_account và SELECT trên nv_premium cho vai trò chạy ứng dụng. Quyền ghi gói dành cho quản trị viên hoặc dịch vụ xác minh thanh toán riêng.

Kiểm tra địa chỉ HTTPS bằng `curl.exe -i https://api.example.com/v1/me` sau khi thay tên miền. Không có token phải nhận 401. Tránh dán token vào lệnh, lịch sử shell hoặc chat.

### Supabase và Render

Với dự án Supabase mới, chạy một lần `supabase/setup.sql` trong SQL Editor thay cho bước tạo bảng mặc định. Giữ schema `nhipvi` ngoài danh sách schema công khai qua Data API. RLS phân quyền theo vai trò PostgreSQL. Backend chịu trách nhiệm giới hạn từng tài khoản theo Google subject đã xác thực.

Đặt mật khẩu riêng cho `nhipvi_api` qua trình quản lý vai trò hoặc lệnh `\password nhipvi_api` trong psql khi kết nối bằng tài khoản quản trị. Lưu mật khẩu trong biến bí mật DB_PASSWORD của Render. Dùng Session pooler với DB_USER là `nhipvi_api.<project-ref>`, SPRING_SQL_INIT_MODE là `never` và JDBC_DATABASE_URL là `jdbc:postgresql://<pooler-host>:5432/postgres?currentSchema=nhipvi&sslmode=verify-full&sslrootcert=/etc/secrets/supabase-ca.crt`. Cung cấp chứng chỉ CA phù hợp của Supabase qua Secret Files trên Render với tên `supabase-ca.crt`. Không lưu thông tin đăng nhập trong Git.

## 3. Kết nối ứng dụng

Tạo tệp `.env.local` tại thư mục chứa package.json. Thay các giá trị mẫu bằng cấu hình công khai. Không đưa thông tin đăng nhập máy chủ, mật khẩu hoặc khóa bí mật vào EXPO_PUBLIC.

```dotenv
EXPO_PUBLIC_DEMO=0
EXPO_PUBLIC_API_ORIGIN=https://api.example.com
EXPO_PUBLIC_GOOGLE_WEB_CLIENT_ID=YOUR_WEB_CLIENT_ID
# EXPO_PUBLIC_GOOGLE_IOS_CLIENT_ID=YOUR_IOS_CLIENT_ID
```

Địa chỉ máy chủ chỉ gồm HTTPS và tên miền, có thể kèm cổng. Không thêm /v1/me. Dừng Metro, chạy `npm run android` ở thư mục gốc hoặc tạo bản native mới với các biến trên trong môi trường build. Cấu hình web, Expo Go, bản minh họa và bản thiếu biến không hiển thị đăng nhập.

Mở **Tiện ích → Cài đặt → Đăng nhập bằng Google**. Giao diện hiển thị mã tài khoản, kiểm tra gói, đăng xuất và xóa tài khoản. Sau khi cấp quyền trên máy chủ, nhấn **Kiểm tra gói**. Nếu hộp thoại Google trả về lỗi cấu hình, kiểm tra đúng dự án, Web Client ID và cặp package/SHA-1 của nguồn cài ứng dụng.

## 4. Thử quyền Premium

API chỉ nhận Google ID token trong Authorization Bearer. Máy chủ kiểm tra chữ ký, đơn vị phát hành, đối tượng nhận, mã chủ thể và thời hạn. [Tài liệu xác minh của Google](https://developers.google.com/identity/gsi/web/guides/verify-google-id-token).

| Phương thức | Đường dẫn | Kết quả |
|---|---|---|
| POST | /v1/me | Tạo tài khoản khi chủ động đăng nhập hoặc trả về tài khoản hiện tại |
| GET | /v1/me | Đọc quyền của chính tài khoản, trả về 404 nếu đã xóa |
| DELETE | /v1/me | Xóa tài khoản và quyền Premium, trả về 204 |

Chỉ ở cơ sở dữ liệu thử, quản trị viên có thể cấp 7 ngày cho mã tài khoản UUID lấy từ Cài đặt. Thay YOUR_ACCOUNT_UUID trước khi chạy trong công cụ PostgreSQL.

```sql
INSERT INTO nv_premium (account_id, valid_until)
VALUES ('YOUR_ACCOUNT_UUID', CURRENT_TIMESTAMP + INTERVAL '7 days')
ON CONFLICT (account_id) DO UPDATE SET valid_until = EXCLUDED.valid_until;
```

Để thu hồi, chạy `DELETE FROM nv_premium WHERE account_id = 'YOUR_ACCOUNT_UUID';` rồi kiểm tra gói trên máy. Không có API công khai tự cấp Premium. Khi có quyền, ứng dụng tắt quảng cáo và bỏ giới hạn số ví. Khi mất quyền, ví cũ được giữ nguyên. Quyền đã xác minh được lưu tối đa 24 giờ và không quá thời hạn còn lại của gói. Máy ngoại tuyến có thể nhận thay đổi muộn. Bản này chưa đồng bộ sổ hoặc giới hạn số thiết bị.

## 5. Trước khi phát hành

- Kiểm tra đăng nhập, đổi tài khoản, đăng xuất, mất mạng, thu hồi Premium và xóa tài khoản trên thiết bị thật. Xác nhận sổ không thay đổi.
- Cập nhật chính sách công khai, Data safety, quyền truy cập ứng dụng và quy trình xóa tài khoản trên Play Console. Cung cấp [đường dẫn yêu cầu xóa](https://baopham101.github.io/nhipVi/privacy.html#delete) sau khi cập nhật website và xác minh quy trình hỗ trợ.
- Kiểm tra lại cấu hình OAuth, quyền hạn PostgreSQL, HTTPS, chính sách lưu nhật ký và bản sao lưu. Thử xác minh đơn hàng phía máy chủ trước khi bán Premium.

## Google Play Billing

Mặc định PLAY_BILLING_ENABLED=false. Triển khai riêng từ nhipVi_BE. Không đưa khóa JSON, mã mua hàng hay dữ liệu người dùng vào Git, log, ảnh chụp hoặc biến EXPO_PUBLIC.

1. Trên Supabase đã có setup.sql, chạy supabase/billing.sql bằng tài khoản chủ dự án. Giữ SPRING_SQL_INIT_MODE=never. Bảng nhipvi.nv_play_purchase tách khỏi quyền thủ công nv_premium. Xóa tài khoản sẽ xóa bản ghi mua hàng theo khóa ngoại.
2. Bật Google Play Android Developer API trên Google Cloud. Tạo service account riêng, mời email dịch vụ vào Play Console chỉ cho com.nhipvi.app với quyền xem dữ liệu tài chính và quản lý đơn hàng, gói đăng ký theo [hướng dẫn Google](https://developers.google.com/android-publisher/getting_started).
3. Trên Render, thêm Secret File google-play.json chứa JSON của tài khoản dịch vụ, giữ nguyên chứng chỉ Supabase. Đặt GOOGLE_APPLICATION_CREDENTIALS=/etc/secrets/google-play.json và PLAY_BILLING_ENABLED=true sau khi cấu hình sản phẩm. Triển khai lại rồi kiểm tra GET /v1/me có billingId khi đã xác thực. Tắt cờ cũng tạm dừng quyền từ Play, vẫn giữ quyền thủ công.
4. POST /v1/me/play nhận product và token qua HTTPS với Google ID token như /v1/me. Chấp nhận nhipvi_premium (monthly, yearly) và nhipvi_lifetime. Máy chủ đối chiếu mã liên kết tài khoản, kiểm tra trạng thái, lưu trước khi xác nhận và không tiêu thụ giao dịch trọn đời. Không ghi nội dung yêu cầu hoặc URL gọi Google vào nhật ký.
5. Khi truy vấn tài khoản, máy chủ kiểm tra lại giao dịch sau 15 phút hoặc khi đến hạn. Giao dịch chưa xác nhận được thử lại khi đồng bộ. Thiết bị có thể khôi phục khi mở lại ứng dụng. Chưa có RTDN hay tác vụ chạy độc lập khi người dùng vắng mặt. Trước khi bán rộng rãi, bổ sung theo dõi đơn chưa xác nhận và thông báo thời gian thực. Kiểm tra tài khoản thử, quyền bị thu hồi, gia hạn và hoàn tiền trên Play.

### Trạng thái Premium

GET /v1/me?refreshPlan=true yêu cầu xác minh lại với Play khi mở Quản lý Premium. premiumKind có thể là monthly, yearly, lifetime, manual, subscription (chưa biết kỳ hạn) hoặc expired. renewal là renewing, cancelled, grace hoặc null khi chưa xác định. Chỉ plan và premiumUntil quyết định quyền sử dụng. Trạng thái cancelled vẫn có quyền tới thời điểm hết hạn. Các trường mới không yêu cầu đổi schema.
