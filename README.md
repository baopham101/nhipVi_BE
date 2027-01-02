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
5. Khi truy vấn tài khoản, máy chủ kiểm tra lại giao dịch sau 15 phút hoặc khi đến hạn. Giao dịch chưa xác nhận được thử lại khi đồng bộ. Thiết bị có thể khôi phục khi mở lại ứng dụng. RTDN cần được bật theo hướng dẫn bên dưới. Chưa có tác vụ định kỳ rà soát đơn chưa xác nhận. Kiểm tra tài khoản thử, quyền bị thu hồi, gia hạn và hoàn tiền trên Play.

### Trạng thái Premium

GET /v1/me?refreshPlan=true yêu cầu xác minh lại với Play khi mở Quản lý Premium. premiumKind có thể là monthly, yearly, lifetime, manual, subscription (chưa biết kỳ hạn) hoặc expired. renewal là renewing, cancelled, grace hoặc null khi chưa xác định. Chỉ plan và premiumUntil quyết định quyền sử dụng. Trạng thái cancelled vẫn có quyền tới thời điểm hết hạn. Các trường mới không yêu cầu đổi schema.

### Thông báo Google Play (RTDN)

Không cần chạy thêm SQL. Để trống cả hai biến PLAY_PUSH khi chưa sử dụng. Endpoint sẽ từ chối mọi yêu cầu.

1. Bật Cloud Pub/Sub API trong dự án Google Cloud. Tạo topic nhipvi-play-events, không cần tạo subscription mặc định. Cấp Pub/Sub Publisher trên riêng topic này cho google-play-developer-notifications@system.gserviceaccount.com.
2. Tạo service account nhipvi-play-push không gán quyền dự án và không tạo khóa JSON. Đảm bảo service agent Pub/Sub có quyền tạo OIDC token cho tài khoản này (Service Account Token Creator trên service account nếu chưa có). Người tạo subscription cần quyền actAs trên tài khoản gửi.
3. Trên Render đặt PLAY_PUSH_EMAIL bằng email của service account gửi, PLAY_PUSH_AUDIENCE bằng https://nhipvi-api.onrender.com/v1/play/rtdn. Giữ PLAY_BILLING_ENABLED=true và cấu hình xác minh Google Play đang dùng. Triển khai lại.
4. Tạo push subscription cho topic trên. Endpoint và Audience đều bằng chính xác PLAY_PUSH_AUDIENCE. Bật Authentication với service account gửi. Giữ payload wrapping, đặt thời hạn xác nhận 120 giây và thử lại với exponential backoff.
5. Trong Play Console, chọn Nhịp Ví → Monetise with Play → Monetisation setup. Bật Real-time developer notifications, nhập projects/PROJECT_ID/topics/nhipvi-play-events (dùng ID dự án), chọn cả thuê bao và sản phẩm mua một lần. Gửi thử, xác nhận log RTDN test received ở Render và HTTP 204 trước khi kết luận thành công.
6. Dùng license tester để mua, hủy gia hạn và chờ hết hạn. Kiểm tra cả hoàn tiền có thu hồi. Đối chiếu valid_until và checked_at, không sao chép token vào log. Theo dõi lỗi push và số tin nhắn chưa xác nhận trên Pub/Sub.

Chỉ đồng bộ mã giao dịch đã liên kết tài khoản. Sự kiện đến trước lần xác minh đầu tiên được bỏ qua, sau đó luồng mua hoặc khôi phục sẽ hỏi Google. Không tạo tài khoản từ RTDN. Khi Google tạm lỗi, Pub/Sub có thể thử lại. Ứng dụng ngoại tuyến nhận thay đổi ở lần xác minh thành công tiếp theo hoặc mất quyền khi hết hạn lưu cục bộ.

### Play Integrity tiêu chuẩn cho yêu cầu mua và khôi phục

1. Trong Play Console → App integrity → Play Integrity API, liên kết dự án Cloud dùng cho thông tin xác thực trên Render. Bật Play Integrity API trong dự án đó. Dùng số dự án (Project number), kiểm tra lại dự án của tài khoản dịch vụ đang dùng trước khi bật.
2. Đặt PLAY_INTEGRITY_PROJECT bằng số dự án và PLAY_INTEGRITY_MODE=MONITOR trên Render. OFF là mặc định. Android từ 0.3.1 nhận số dự án qua /v1/me, tạo bằng chứng mới cho từng lần gửi biên nhận. Máy chủ xác minh bằng Google, đối chiếu tài khoản, sản phẩm, mã giao dịch, thời gian, ứng dụng, giấy phép và thiết bị. Không ghi token vào log.
3. Cài từ Internal Testing, thử mua và khôi phục trên thiết bị thật. Kiểm tra log Play Integrity MONITOR ok. missing có thể đến từ bản cũ hoặc SDK gặp lỗi, unavailable là lỗi dịch vụ, rejected là bằng chứng không hợp lệ. MONITOR vẫn kiểm tra biên nhận với Google Play như trước.
4. Chỉ cân nhắc ENFORCE khi đã kiểm tra tỷ lệ lỗi, người mua đã cập nhật và đã thử phục hồi giao dịch. Chế độ này từ chối xác minh mua hoặc khôi phục khi thiếu bằng chứng hợp lệ (412) hoặc dịch vụ lỗi (503), kể cả bản cũ. Trở về MONITOR nếu cần. Không chặn đăng nhập, đọc sổ hoặc kiểm tra hạn gói đã liên kết. Không đảm bảo chống can thiệp vào mã cục bộ.

[RTDN](https://developer.android.com/google/play/billing/getting-ready) · [Pub/Sub OIDC](https://cloud.google.com/pubsub/docs/authenticate-push-subscriptions) · [Play Integrity](https://developer.android.com/google/play/integrity/standard)

### Lịch sử quyền Premium

1. Đợi Render triển khai phiên bản hỗ trợ lịch sử. Hệ thống tiếp tục hỗ trợ bảng cũ trong lúc chờ. Chạy supabase/billing-history.sql sau billing.sql một lần trong Supabase SQL Editor bằng chủ sở hữu schema. Không cần đổi biến môi trường. Không hạ cấp về phiên bản chưa hỗ trợ ngày trống.
2. Bảng nv_play_purchase chứa trạng thái mới nhất. valid_until là hạn quyền truy cập. play_expires_at là hạn thuê bao gần nhất Google trả về, có thể còn trong tương lai ngay cả khi quyền đã bị thu hồi. Khi không có ngày thật, trường này để trống. Gói trọn đời không có ngày kết thúc thuê bao.
3. Bảng nv_play_history ghi lại các lần thay đổi sau khi xác minh. observed_at là lúc ghi nhận, không phải lúc thu tiền. Dòng legacy chỉ là ảnh chụp trạng thái cũ, không suy diễn thời điểm hết hạn từ checked_at. Không có doanh thu hoặc số tiền hoàn trong bảng này. Xóa tài khoản sẽ xóa lịch sử theo giao dịch.
4. Dùng truy vấn chỉ đọc dưới đây. Không chia sẻ token, mã tài khoản hoặc dữ liệu nhận dạng.

```sql
SELECT p.product, h.base_plan, h.play_state, h.renewal, h.acknowledged,
       h.play_expires_at AT TIME ZONE 'Asia/Ho_Chi_Minh' AS expires_vn,
       h.observed_at AT TIME ZONE 'Asia/Ho_Chi_Minh' AS observed_vn
FROM nhipvi.nv_play_history h
JOIN nhipvi.nv_play_purchase p USING (purchase_id)
ORDER BY h.observed_at DESC LIMIT 10;
```

Kiểm thử migration độc lập bằng node supabase/history-test.cjs sau khi đặt NODE_PATH tới node_modules chứa @electric-sql/pglite. Kiểm thử chỉ dùng PostgreSQL tạm trong bộ nhớ.

### Bảo vệ Purchase Token trên Render và Supabase

1. Xác nhận Render đã chạy phiên bản có PlayTokenVault. Giữ PLAY_BILLING_ENABLED=true. Trên Supabase đã chạy billing-history.sql, dùng chủ schema chạy supabase/billing-vault.sql. Tệp này chuẩn bị bảng và quyền, không chứa khóa. Tránh giao dịch trong lúc chuyển đổi.
2. Tạo khóa ngẫu nhiên 32 byte dạng 64 ký tự hex một lần cho mỗi môi trường. Từ thư mục backend trên Windows, dùng .\tools\PlayTokenKey.ps1 -Create **chỉ khi chưa tạo khóa**. Bản DPAPI ở %LOCALAPPDATA%\NhipVi\vault\play-token-v1.dpapi gắn với máy và người dùng Windows, cần lưu thêm khóa trong trình quản lý mật khẩu riêng.
3. Tắt đồng bộ và lịch sử clipboard trước khi dùng .\tools\PlayTokenKey.ps1 -Copy. Lưu vào kho mật khẩu rồi dán vào giá trị PLAY_TOKEN_KEY trên Render. Xóa clipboard ngay. Không gửi cho người khác, không lưu trong Git, SQL, ứng dụng hoặc ảnh chụp. Không dùng nút Generate để thay thế khóa.
4. Lưu và deploy. Khi khởi động lần đầu với khóa, backend khóa hàng điều phối, chuyển đổi các giao dịch cũ theo lô trong một transaction rồi ghi log Play token vault initialized kèm số lượng. Nếu có lỗi trước commit, toàn bộ chuyển đổi được hoàn tác. Sau commit, kể cả khi deploy lỗi ở bước khác, mọi phiên bản chạy tiếp phải hỗ trợ mã hóa và dùng đúng khóa đó. Nếu mất cấu hình, khôi phục khóa từ bản sao, không xóa key_check. Không hạ cấp về bản cũ. Chưa hỗ trợ đổi khóa trực tiếp.
5. Kiểm tra bằng truy vấn chỉ đọc bên dưới. Cần enabled=true và pending=0. Sau khi Render Live, thử Khôi phục giao dịch mua và kiểm tra phản hồi RTDN trên giao dịch thử để xác nhận luồng thực tế.

```sql
SELECT (SELECT key_check IS NOT NULL FROM nhipvi.nv_play_vault WHERE id=1) AS enabled,
       count(*) AS total,
       count(*) FILTER (WHERE token_cipher IS NULL OR token_cipher NOT LIKE 'v1.%'
                         OR token !~ '^sha256:[0-9a-f]{64}$') AS pending
FROM nhipvi.nv_play_purchase;
```

Sau kích hoạt, token chứa chỉ mục SHA-256 có tiền tố. token_cipher chứa bản mã AES-256-GCM với nonce ngẫu nhiên 12 byte và thẻ xác thực 128 bit, ràng buộc với tài khoản, sản phẩm và chỉ mục. Không sao chép token vào lịch sử. Cơ chế này bảo vệ dữ liệu trong bảng hiện tại khi chỉ cơ sở dữ liệu bị lộ. Bản sao lưu cũ có thể còn token rõ. Giới hạn quyền truy cập bản sao, nhật ký và Render. Không bật ghi tham số SQL hoặc nội dung HTTP.

## Phiên Premium Demo

POST /v1/demo dùng mã ngẫu nhiên 128 bit trong tiêu đề Authorization theo dạng Demo rồi một dấu cách và 32 ký tự hex thường. Không ghi tiêu đề này vào log. API mặc định tắt nếu DEMO_CODE_SHA256 thiếu hoặc không đúng định dạng. Chỉ cấp phiên 4 giờ trong bộ nhớ ứng dụng. Không tạo mã JWT, tài khoản, giao dịch mua hoặc quyền quản trị. Không có thay đổi Supabase. Giới hạn 8 lần sai mỗi phút theo địa chỉ kết nối trên từng tiến trình, có thể dùng chung qua proxy.

Chạy tools/DemoAccess.ps1 trên Windows với -Action Create duy nhất một lần. Mã được bảo vệ bằng DPAPI của người dùng Windows trong LocalAppData/NhipVi/demo-access.dpapi. Chạy với -Action Render để sao chép mã băm vào biến DEMO_CODE_SHA256 của Render. Sau khi triển khai, dùng -Action Play để sao chép mã gốc vào trường Password trong Sign-in details. Không gửi mã vào chat hoặc Git. Xóa lịch sử clipboard sau khi dán. Thử nhập trên bản Android 19 trở lên, kiểm tra các tính năng Premium và kết thúc phiên.

Muốn ngừng cấp phiên mới, bỏ biến và triển khai lại. Muốn đổi mã, lưu bản cũ ở nơi an toàn ngoài Git, đổi tên tệp DPAPI rồi tạo mã mới và cập nhật cả Render lẫn Play Console. Phiên đã cấp có thể hoạt động đến khi hết hạn. Không thay mã giữa đợt xét duyệt.

## Online assistant

Set CLOUDFLARE_ACCOUNT_ID and CLOUDFLARE_API_TOKEN on the Render web service.
Create an account-scoped Workers AI token at https://developers.cloudflare.com/workers-ai/get-started/rest-api/
with Workers AI Read and Edit. Never put the token in Expo, source control or logs.
With either variable absent, POST /v1/me/assistant returns 503 to an authenticated valid request.
The endpoint requires the existing Google ID token, an existing account and explicit session consent.
It sends only chat content to the fixed Cloudflare model, never the ID token or ledger.
The five-success daily free limit uses Asia/Ho_Chi_Minh and resets on process restart.
This trial assumes one Render instance. The app also enforces its shared device chat quota.
Premium is subject to service capacity and Cloudflare quota. Use the Free plan for testing.
Before scaling, persist usage counters across restarts and replicas.

Smoke test on Android with a signed-in account and synthetic text only. Enable online AI,
send “Gợi ý cách tiết kiệm tiền ăn”, then ask “Cho mình một ví dụ nữa”.
Check a reply marked AI online, turn it off and confirm offline reports still work.
Do not log authorization headers, request bodies or provider output.
