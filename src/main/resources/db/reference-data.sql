-- Reference data. Runs on every startup and only adds rows that are missing.
-- Codes match the ids used by Admin Web and the mobile app.

-- Roles
INSERT INTO roles (role_name) VALUES
    ('TRAVELLER'),
    ('BUSINESS_OWNER'),
    ('ADMIN')
ON CONFLICT DO NOTHING;


-- 1. Provinces: the 34 provincial units in effect since 2025-07-01
INSERT INTO provinces (code, name) VALUES
    ('hanoi', 'Hà Nội'),
    ('hue', 'Huế'),
    ('haiphong', 'Hải Phòng'),
    ('danang', 'Đà Nẵng'),
    ('hcm', 'TP. Hồ Chí Minh'),
    ('cantho', 'Cần Thơ'),
    ('laichau', 'Lai Châu'),
    ('dienbien', 'Điện Biên'),
    ('sonla', 'Sơn La'),
    ('langson', 'Lạng Sơn'),
    ('quangninh', 'Quảng Ninh'),
    ('thanhhoa', 'Thanh Hóa'),
    ('nghean', 'Nghệ An'),
    ('hatinh', 'Hà Tĩnh'),
    ('caobang', 'Cao Bằng'),
    ('tuyenquang', 'Tuyên Quang'),
    ('laocai', 'Lào Cai'),
    ('thainguyen', 'Thái Nguyên'),
    ('phutho', 'Phú Thọ'),
    ('bacninh', 'Bắc Ninh'),
    ('hungyen', 'Hưng Yên'),
    ('ninhbinh', 'Ninh Bình'),
    ('quangtri', 'Quảng Trị'),
    ('quangngai', 'Quảng Ngãi'),
    ('gialai', 'Gia Lai'),
    ('khanhhoa', 'Khánh Hòa'),
    ('lamdong', 'Lâm Đồng'),
    ('daklak', 'Đắk Lắk'),
    ('dongnai', 'Đồng Nai'),
    ('tayninh', 'Tây Ninh'),
    ('vinhlong', 'Vĩnh Long'),
    ('dongthap', 'Đồng Tháp'),
    ('camau', 'Cà Mau'),
    ('angiang', 'An Giang')
ON CONFLICT DO NOTHING;


-- 2. Place Categories: 4 service groups, then their subtypes. Places reference a subtype.
INSERT INTO place_categories (code, name) VALUES
    ('lodging', 'Lưu trú'),
    ('fnb', 'Ẩm thực'),
    ('attraction', 'Vui chơi & Tham quan'),
    ('shopping', 'Mua sắm & Đặc sản')
ON CONFLICT DO NOTHING;

INSERT INTO place_categories (code, name, parent_id)
SELECT sub.code, sub.name, parent.category_id
FROM (VALUES
    ('hotel', 'Khách sạn', 'lodging'),
    ('resort', 'Resort', 'lodging'),
    ('homestay', 'Homestay', 'lodging'),
    ('villa', 'Villa', 'lodging'),
    ('restaurant', 'Nhà hàng', 'fnb'),
    ('cafe', 'Quán cà phê', 'fnb'),
    ('localEatery', 'Quán ăn địa phương', 'fnb'),
    ('barPub', 'Bar & Pub', 'fnb'),
    ('heritage', 'Di tích & Di sản', 'attraction'),
    ('amusementPark', 'Khu vui chơi', 'attraction'),
    ('park', 'Công viên', 'attraction'),
    ('scenicSpot', 'Danh lam thắng cảnh', 'attraction'),
    ('checkinSpot', 'Điểm check-in', 'attraction'),
    ('nightMarket', 'Chợ đêm', 'shopping'),
    ('specialtyStore', 'Cửa hàng đặc sản', 'shopping'),
    ('souvenirShop', 'Cửa hàng lưu niệm', 'shopping'),
    ('craftVillage', 'Làng nghề', 'shopping')
) AS sub(code, name, parent_code)
JOIN place_categories parent ON parent.code = sub.parent_code
ON CONFLICT DO NOTHING;


-- 3. (bỏ) "interests"/"plan_interests": sở thích của chuyến được lưu ở travel_plans.category_codes
-- từ lâu rồi (xem PlanInterestRepository cũ), bảng này không còn được ứng dụng đọc/ghi nữa nên
-- không seed thêm — 2 bảng cũ vẫn còn trong DB, có thể DROP thủ công sau khi xác nhận trống.


-- 4. Transport Modes
INSERT INTO transport_modes (code, name) VALUES
    ('plane', 'Máy bay'),
    ('train', 'Tàu hỏa'),
    ('bus', 'Xe khách'),
    ('car', 'Ô tô'),
    ('motorbike', 'Xe máy'),
    ('walk', 'Đi bộ'),
    ('other', 'Khác')
ON CONFLICT DO NOTHING;


-- 5. Special Needs
-- Bỏ "Khác", "Hạn chế đồ ăn", "Dị ứng thực phẩm": xóa tham chiếu đã chọn trước rồi mới xóa chính
-- nó (an toàn với DB đã có dữ liệu)
DELETE FROM preference_special_needs
WHERE special_need_id IN (
    SELECT special_need_id FROM special_needs WHERE code IN ('other', 'diet', 'allergy')
);

DELETE FROM special_needs WHERE code IN ('other', 'diet', 'allergy');

INSERT INTO special_needs (code, name) VALUES
    ('vegetarian', 'Ăn chay'),
    ('kids', 'Phù hợp trẻ em'),
    ('elderly', 'Phù hợp người lớn tuổi'),
    ('pets', 'Thân thiện với thú cưng'),
    ('disability', 'Người khuyết tật'),
    ('largeGroup', 'Nhóm đông người'),
    ('limitedMobility', 'Hạn chế vận động mạnh'),
    ('quietSpace', 'Ưu tiên không gian yên tĩnh')
ON CONFLICT DO NOTHING;


-- 6. System Settings: defaults the admin can change later
INSERT INTO system_settings (setting_key, setting_value) VALUES
    ('platform_name', 'Smart Travel Vietnam'),
    ('listing_sla_hours', '24'),
    ('session_timeout_minutes', '30')
ON CONFLICT DO NOTHING;


-- 7. Gói quảng cáo mặc định của đối tác: admin đổi giá, thêm gói trên trang quản trị
INSERT INTO ad_packages (code, name, description, price, duration_days, max_places, status, sort_order) VALUES
    ('BASIC_3', 'Gói Cơ bản', 'Quảng cáo 3 địa điểm trên trang chủ trong 30 ngày', 100000, 30, 3, 'ACTIVE', 1)
ON CONFLICT DO NOTHING;


-- 8. Form option groups: lựa chọn trên form "Lập kế hoạch" mà admin chỉnh được (FormOptionService).
-- Mã group cố định; "PACE" dùng đúng mã travel_plans.travel_pace (RELAXED/BALANCED/PACKED) và
-- "TRANSPORT" dùng đúng mã TripTransport ở frontend (walk/car/motorbike) để client gửi thẳng
-- option.code lên API, không cần bảng dịch mã riêng.
-- (Không seed "đi cùng ai"/"ngân sách": kiểm tra lại thấy 2 field đó trên form hiện chỉ là ô nhập
-- số/tiền tự do, không phải picker — các hằng số cũ COMPANION_OPTIONS/PLAN_BUDGET_OPTIONS không
-- được UI nào dùng tới nên đã bỏ hẳn thay vì seed dữ liệu không ai đọc. "Lưu trú" không nằm trong
-- nhóm này vì đã có bảng place_categories/nhóm "lodging" quản lý riêng, admin chỉnh ở trang
-- "Loại hình dịch vụ".)
INSERT INTO form_option_groups (group_code, label) VALUES
    ('PACE', 'Nhịp độ chuyến đi'),
    ('DINING_STYLE', 'Phong cách ăn uống'),
    ('TRANSPORT', 'Phương tiện di chuyển')
ON CONFLICT DO NOTHING;

INSERT INTO form_options (group_code, option_code, label, icon, extra, sort_order) VALUES
    ('PACE', 'RELAXED', 'Thư giãn', NULL,
        '{"english": "Relaxed", "perDay": "2-3 điểm/ngày", "description": "Thong thả tận hưởng, không hối hả, nhiều thời gian tự do cafe ngắm cảnh."}'::jsonb, 1),
    ('PACE', 'BALANCED', 'Cân bằng', NULL,
        '{"english": "Balanced", "perDay": "3-4 điểm/ngày", "description": "Hài hòa giữa nghỉ ngơi, ẩm thực và tham quan các địa danh tiêu biểu."}'::jsonb, 2),
    ('PACE', 'PACKED', 'Khám phá tối đa', NULL,
        '{"english": "Packed", "perDay": "5-6 điểm/ngày", "description": "Trải nghiệm phong phú, tận dụng trọn vẹn từng khoảnh khắc trong ngày."}'::jsonb, 3),

    ('DINING_STYLE', 'VEGETARIAN', 'Ăn chay', NULL, NULL, 1),
    ('DINING_STYLE', 'LOCAL', 'Ẩm thực địa phương', NULL, NULL, 2),
    ('DINING_STYLE', 'INTERNATIONAL', 'Ẩm thực quốc tế', NULL, NULL, 3),
    ('DINING_STYLE', 'SEAFOOD', 'Hải sản', NULL, NULL, 4),
    ('DINING_STYLE', 'BUFFET', 'Buffet', NULL, NULL, 5),
    ('DINING_STYLE', 'FAST_FOOD', 'Đồ ăn nhanh', NULL, NULL, 6),
    ('DINING_STYLE', 'PASTRIES', 'Bánh ngọt', NULL, NULL, 7),

    ('TRANSPORT', 'walk', 'Đi bộ', 'directions_walk', NULL, 1),
    ('TRANSPORT', 'car', 'Ô tô', 'directions_car', NULL, 2),
    ('TRANSPORT', 'motorbike', 'Xe máy', 'two_wheeler', NULL, 3)
ON CONFLICT DO NOTHING;


-- 9. Preference questions: màn "Sở thích du lịch" (PreferenceQuestionService), dùng lại cho mọi
-- chuyến đi mới. Mã câu hỏi/lựa chọn giữ nguyên như bộ EXPERIENCE_CODES cũ để không phá dữ liệu
-- user đã lưu.
INSERT INTO preference_questions (code, icon, title, subtitle, sort_order) VALUES
    ('purpose', 'favorite', 'Bạn mong muốn điều gì từ chuyến đi này?', 'Chọn cảm xúc hoặc mục đích bạn hướng đến.', 1),
    ('style', 'explore', 'Bạn thích du lịch theo phong cách nào?', 'Hãy chọn cách bạn thích tận hưởng hành trình.', 2),
    ('experience', 'auto_awesome', 'Trải nghiệm nào khiến bạn hào hứng?', 'Chọn những hoạt động mà bạn thực sự muốn thử.', 3),
    ('memory', 'photo_library', 'Bạn muốn mang điều gì về sau chuyến đi?', 'Điều khiến một chuyến đi trở nên đáng nhớ.', 4)
ON CONFLICT DO NOTHING;

INSERT INTO preference_question_options (question_id, code, emoji, label, sort_order)
SELECT q.question_id, o.code, o.emoji, o.label, o.sort_order
FROM (VALUES
    ('purpose', 'PURPOSE_RELAX', '🌿', 'Thư giãn & chữa lành', 1),
    ('purpose', 'PURPOSE_ADVENTURE', '🧭', 'Khám phá & phiêu lưu', 2),
    ('purpose', 'PURPOSE_BOND', '💗', 'Gắn kết người thân', 3),
    ('purpose', 'PURPOSE_FUN', '🎉', 'Vui chơi & giải trí', 4),
    ('purpose', 'PURPOSE_CULTURE', '🏛️', 'Tìm hiểu văn hóa', 5),
    ('purpose', 'PURPOSE_ROMANCE', '🌅', 'Tạo kỷ niệm lãng mạn', 6),

    ('style', 'STYLE_QUIET', '🍃', 'Yên tĩnh, nhẹ nhàng', 1),
    ('style', 'STYLE_ACTIVE', '⚡', 'Năng động, sôi nổi', 2),
    ('style', 'STYLE_FREE', '✨', 'Tự do, ngẫu hứng', 3),
    ('style', 'STYLE_PLANNED', '📋', 'Có kế hoạch rõ ràng', 4),
    ('style', 'STYLE_COMFORT', '💎', 'Thoải mái, tiện nghi', 5),
    ('style', 'STYLE_LOCAL', '🎒', 'Gần gũi địa phương', 6),

    ('experience', 'EXPERIENCE_NATURE', '🏞️', 'Khám phá thiên nhiên', 1),
    ('experience', 'EXPERIENCE_FOOD', '🍜', 'Thưởng thức ẩm thực', 2),
    ('experience', 'EXPERIENCE_PHOTO', '📸', 'Chụp ảnh, check-in', 3),
    ('experience', 'EXPERIENCE_OUTDOOR', '🚣', 'Hoạt động ngoài trời', 4),
    ('experience', 'EXPERIENCE_ART_CULTURE', '🎨', 'Nghệ thuật & văn hóa', 5),
    ('experience', 'EXPERIENCE_WELLNESS', '🧘', 'Nghỉ dưỡng & chăm sóc', 6),

    ('memory', 'MEMORY_PHOTOS', '📷', 'Những bức ảnh đẹp', 1),
    ('memory', 'MEMORY_STORIES', '📖', 'Câu chuyện & kiến thức', 2),
    ('memory', 'MEMORY_UNFORGETTABLE', '💫', 'Trải nghiệm khó quên', 3),
    ('memory', 'MEMORY_TOGETHER', '🤝', 'Kỷ niệm cùng mọi người', 4)
) AS o(question_code, code, emoji, label, sort_order)
JOIN preference_questions q ON q.code = o.question_code
ON CONFLICT DO NOTHING;
