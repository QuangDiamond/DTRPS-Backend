-- Preserve existing option codes and Admin changes. Only backfill metadata that has never been set.
INSERT INTO form_option_groups (group_code, label) VALUES
    ('SPECIAL_NEED', 'Nhu cầu đặc biệt'),
    ('COMPANION', 'Hình thức đồng hành'),
    ('BUDGET', 'Mức ngân sách dùng để gợi ý')
ON CONFLICT DO NOTHING;

INSERT INTO form_options (group_code, option_code, label, sort_order, active) VALUES
    ('SPECIAL_NEED', 'vegetarian', 'Ăn chay', 1, true),
    ('SPECIAL_NEED', 'kids', 'Phù hợp trẻ em', 2, true),
    ('SPECIAL_NEED', 'elderly', 'Phù hợp người lớn tuổi', 3, true),
    ('SPECIAL_NEED', 'pets', 'Thân thiện với thú cưng', 4, true),
    ('SPECIAL_NEED', 'disability', 'Người khuyết tật', 5, true),
    ('SPECIAL_NEED', 'largeGroup', 'Nhóm đông người', 6, true),
    ('SPECIAL_NEED', 'limitedMobility', 'Hạn chế vận động mạnh', 7, true),
    ('SPECIAL_NEED', 'quietSpace', 'Ưu tiên không gian yên tĩnh', 8, true),
    ('TRANSPORT', 'bus', 'đi xe khách', 17, false),
    ('TRANSPORT', 'train', 'đi tàu hỏa', 18, false),
    ('TRANSPORT', 'plane', 'đi máy bay', 19, false),
    ('COMPANION', 'solo', 'Solo', 11, true),
    ('COMPANION', 'couple', 'Cặp đôi', 12, true),
    ('COMPANION', 'family', 'Gia đình', 13, true),
    ('COMPANION', 'friends', 'Nhóm bạn', 14, true),
    ('BUDGET', 'LOW', 'tiết kiệm', 1, true),
    ('BUDGET', 'STANDARD', 'tiêu chuẩn', 2, true),
    ('BUDGET', 'HIGH', 'sang trọng', 3, true)
ON CONFLICT DO NOTHING;

UPDATE form_options o SET recommendation_config = seed.config::jsonb
FROM (VALUES
    ('SPECIAL_NEED', 'kids', '{"semanticPhrase":"phù hợp gia đình có trẻ nhỏ, an toàn cho trẻ em","recommendationReason":"Phù hợp với trẻ nhỏ","matchingKeywords":["trẻ nhỏ","trẻ em"],"limitedMobility":false,"excludedCategoryCodes":["barPub"]}'),
    ('SPECIAL_NEED', 'elderly', '{"semanticPhrase":"phù hợp người lớn tuổi, đi lại nhẹ nhàng","recommendationReason":"Phù hợp người lớn tuổi","matchingKeywords":["người lớn tuổi"],"limitedMobility":true,"recommendationCaution":"Có thể phải leo dốc hoặc đi bộ nhiều – cân nhắc nếu đi cùng người lớn tuổi hay người hạn chế vận động."}'),
    ('SPECIAL_NEED', 'limitedMobility', '{"semanticPhrase":"ít leo dốc, không cần vận động mạnh","limitedMobility":true,"recommendationCaution":"Có thể phải leo dốc hoặc đi bộ nhiều – cân nhắc nếu đi cùng người lớn tuổi hay người hạn chế vận động."}'),
    ('SPECIAL_NEED', 'disability', '{"semanticPhrase":"đi lại thuận tiện, dễ tiếp cận","limitedMobility":true,"recommendationCaution":"Có thể phải leo dốc hoặc đi bộ nhiều – cân nhắc nếu đi cùng người lớn tuổi hay người hạn chế vận động."}'),
    ('SPECIAL_NEED', 'quietSpace', '{"semanticPhrase":"không gian yên tĩnh, ít đông","recommendationReason":"Không gian yên tĩnh, ít đông","matchingKeywords":["yên tĩnh","ít đông","tĩnh lặng"],"limitedMobility":false}'),
    ('SPECIAL_NEED', 'largeGroup', '{"semanticPhrase":"rộng rãi, phù hợp nhóm đông người","recommendationReason":"Rộng rãi, hợp nhóm đông người","matchingKeywords":["rộng","nhóm bạn","đoàn"],"limitedMobility":false}'),
    ('SPECIAL_NEED', 'vegetarian', '{"semanticPhrase":"có món chay","limitedMobility":false,"defaultDiningStyle":"VEGETARIAN"}'),
    ('PACE', 'RELAXED', '{"semanticPhrase":"nhịp độ thư giãn","placesPerDay":3}'),
    ('PACE', 'BALANCED', '{"semanticPhrase":"nhịp độ cân bằng","placesPerDay":4}'),
    ('PACE', 'PACKED', '{"semanticPhrase":"nhịp độ dày, khám phá nhiều nơi","placesPerDay":6}'),
    ('DINING_STYLE', 'VEGETARIAN', '{"semanticPhrase":"có món chay","matchingKeywords":["món chay","đồ chay","thực đơn chay","ăn chay","thuần chay","nhà hàng chay","quán chay"]}'),
    ('DINING_STYLE', 'LOCAL', '{"semanticPhrase":"ẩm thực địa phương","matchingKeywords":["ẩm thực địa phương","món địa phương","đặc sản","món truyền thống","phở bò","bún chả","mì quảng","cơm tấm","bánh xèo","bún bò","cao lầu"],"categoryCodes":["localEatery"]}'),
    ('DINING_STYLE', 'INTERNATIONAL', '{"semanticPhrase":"ẩm thực quốc tế","matchingKeywords":["ẩm thực quốc tế","món quốc tế","món âu","ẩm thực âu","ẩm thực nhật","ẩm thực hàn","ẩm thực thái","ẩm thực trung hoa","món nhật","món hàn","món thái","sushi","ramen","pasta","pizza","steak"]}'),
    ('DINING_STYLE', 'SEAFOOD', '{"semanticPhrase":"hải sản","matchingKeywords":["hải sản","seafood","tôm hùm","cua biển","mực nướng","hàu nướng"]}'),
    ('DINING_STYLE', 'BUFFET', '{"semanticPhrase":"buffet","matchingKeywords":["buffet","ăn tự chọn"]}'),
    ('DINING_STYLE', 'FAST_FOOD', '{"semanticPhrase":"đồ ăn nhanh","matchingKeywords":["đồ ăn nhanh","thức ăn nhanh","fast food","burger","gà rán","pizza","hot dog"]}'),
    ('DINING_STYLE', 'PASTRIES', '{"semanticPhrase":"bánh ngọt","matchingKeywords":["bánh ngọt","bánh kem","tiệm bánh","tiệm patisserie","patisserie","pastry","croissant","macaron","cheesecake","cupcake"]}'),
    ('TRANSPORT', 'walk', '{"semanticPhrase":"đi bộ, dễ tiếp cận từ đường đi bộ"}'),
    ('TRANSPORT', 'car', '{"semanticPhrase":"đi ô tô, đường ô tô thuận tiện, có chỗ đỗ xe"}'),
    ('TRANSPORT', 'motorbike', '{"semanticPhrase":"đi xe máy, đường xe máy thuận tiện"}'),
    ('TRANSPORT', 'bus', '{"semanticPhrase":"đi xe khách, thuận tiện từ bến xe"}'),
    ('TRANSPORT', 'train', '{"semanticPhrase":"đi tàu hỏa, thuận tiện từ ga tàu"}'),
    ('TRANSPORT', 'plane', '{"semanticPhrase":"đi máy bay, thuận tiện di chuyển từ sân bay"}'),
    ('COMPANION', 'solo', '{"semanticPhrase":"Solo","matchingKeywords":["solo"],"recommendationReason":"Phù hợp khi đi một mình","excludedCategoryCodes":[]}'),
    ('COMPANION', 'couple', '{"semanticPhrase":"Cặp đôi","matchingKeywords":["cặp đôi"],"recommendationReason":"Phù hợp cho cặp đôi","excludedCategoryCodes":[]}'),
    ('COMPANION', 'family', '{"semanticPhrase":"Gia đình","matchingKeywords":["gia đình","trẻ nhỏ","family"],"recommendationReason":"Phù hợp cho gia đình có trẻ nhỏ","excludedCategoryCodes":["barPub"]}'),
    ('COMPANION', 'friends', '{"semanticPhrase":"Nhóm bạn","matchingKeywords":["nhóm bạn"],"recommendationReason":"Phù hợp đi cùng nhóm bạn","excludedCategoryCodes":[]}'),
    ('BUDGET', 'LOW', '{"semanticPhrase":"tiết kiệm","budgetUpperBound":4999999.99}'),
    ('BUDGET', 'STANDARD', '{"semanticPhrase":"tiêu chuẩn","budgetUpperBound":12000000}'),
    ('BUDGET', 'HIGH', '{"semanticPhrase":"sang trọng","budgetUpperBound":null}')
) AS seed(group_code, code, config)
WHERE o.group_code = seed.group_code AND o.option_code = seed.code AND o.recommendation_config IS NULL;

UPDATE preference_question_options o SET recommendation_config = seed.config::jsonb
FROM (VALUES
    ('PURPOSE_RELAX', '{"semanticPhrase":"thư giãn, chữa lành, nghỉ dưỡng & spa, không gian thanh bình","recommendationReason":"Hợp mong muốn thư giãn, chữa lành","matchingKeywords":["thư giãn","nghỉ dưỡng","thanh bình","yên bình"]}'),
    ('PURPOSE_ADVENTURE', '{"semanticPhrase":"phiêu lưu & khám phá, leo núi, trekking, trải nghiệm mới lạ","recommendationReason":"Có trải nghiệm phiêu lưu & khám phá","matchingKeywords":["phiêu lưu","trekking","leo núi","mạo hiểm"]}'),
    ('PURPOSE_BOND', '{"semanticPhrase":"gắn kết người thân, hoạt động chung cho gia đình và nhóm bạn","recommendationReason":"Dễ có hoạt động gắn kết người thân","matchingKeywords":["gia đình","nhóm bạn","cùng nhau"]}'),
    ('PURPOSE_FUN', '{"semanticPhrase":"vui chơi & giải trí, khu vui chơi, hoạt động sôi động","recommendationReason":"Có hoạt động vui chơi & giải trí","matchingKeywords":["vui chơi","giải trí","trò chơi"]}'),
    ('PURPOSE_CULTURE', '{"semanticPhrase":"tìm hiểu văn hóa & lịch sử, di tích, bảo tàng, đền chùa","recommendationReason":"Giúp tìm hiểu văn hóa & lịch sử","matchingKeywords":["văn hóa","lịch sử","di tích","bảo tàng"]}'),
    ('PURPOSE_ROMANCE', '{"semanticPhrase":"kỷ niệm lãng mạn cho cặp đôi, ngắm hoàng hôn, khung cảnh thơ mộng","recommendationReason":"Không gian lãng mạn cho kỷ niệm đáng nhớ","matchingKeywords":["lãng mạn","trăng mật","hoàng hôn","thơ mộng"]}'),
    ('STYLE_QUIET', '{"semanticPhrase":"yên tĩnh, nhẹ nhàng, ít đông khách","recommendationReason":"Không gian yên tĩnh, nhẹ nhàng","matchingKeywords":["yên tĩnh","tĩnh lặng","ít khách","ít đông","yên bình"]}'),
    ('STYLE_ACTIVE', '{"semanticPhrase":"năng động, sôi nổi, nhiều hoạt động","recommendationReason":"Không khí sôi động, nhiều hoạt động","matchingKeywords":["sôi động","nhộn nhịp","năng động"]}'),
    ('STYLE_FREE', '{"semanticPhrase":"tự do, ngẫu hứng, dạo phố"}'),
    ('STYLE_PLANNED', '{"semanticPhrase":"điểm tham quan tiêu biểu, nổi tiếng"}'),
    ('STYLE_COMFORT', '{"semanticPhrase":"thoải mái, tiện nghi, dịch vụ chu đáo","recommendationReason":"Thoải mái, nhiều tiện nghi","matchingKeywords":["tiện nghi","máy lạnh","dịch vụ"]}'),
    ('STYLE_LOCAL', '{"semanticPhrase":"gần gũi đời sống địa phương, chợ, làng nghề, ẩm thực đường phố","recommendationReason":"Gần gũi đời sống địa phương","matchingKeywords":["địa phương","người dân","làng","chợ"]}'),
    ('EXPERIENCE_NATURE', '{"semanticPhrase":"thiên nhiên & sinh thái, cảnh đẹp, rừng, biển, hồ","recommendationReason":"Trải nghiệm thiên nhiên & sinh thái","matchingKeywords":["thiên nhiên","sinh thái","rừng"],"categoryCodes":["park","scenicSpot","beach"]}'),
    ('EXPERIENCE_FOOD', '{"semanticPhrase":"thưởng thức ẩm thực, món ăn đặc sản","recommendationReason":"Có ẩm thực, đặc sản để thưởng thức","matchingKeywords":["ẩm thực","đặc sản","món"],"categoryCodes":["restaurant","localEatery","cafe"]}'),
    ('EXPERIENCE_PHOTO', '{"semanticPhrase":"chụp ảnh, check-in, góc ảnh đẹp","recommendationReason":"Nhiều góc chụp ảnh, check-in đẹp","matchingKeywords":["chụp ảnh","check-in","góc ảnh"],"categoryCodes":["checkinSpot","scenicSpot"]}'),
    ('EXPERIENCE_OUTDOOR', '{"semanticPhrase":"hoạt động ngoài trời","recommendationReason":"Có hoạt động ngoài trời","matchingKeywords":["ngoài trời","đạp xe","chèo","đi bộ"],"categoryCodes":["park","scenicSpot","amusementPark","beach"]}'),
    ('EXPERIENCE_ART_CULTURE', '{"semanticPhrase":"nghệ thuật & văn hóa, kiến trúc cổ, làng nghề","recommendationReason":"Có giá trị nghệ thuật, kiến trúc","matchingKeywords":["nghệ thuật","kiến trúc","chạm khắc","làng nghề"],"categoryCodes":["heritage","craftVillage"]}'),
    ('EXPERIENCE_WELLNESS', '{"semanticPhrase":"nghỉ dưỡng & spa, chăm sóc sức khỏe","recommendationReason":"Phù hợp nghỉ dưỡng & chăm sóc","matchingKeywords":["nghỉ dưỡng","spa"],"categoryCodes":["resort"]}'),
    ('MEMORY_PHOTOS', '{"semanticPhrase":"những bức ảnh đẹp, điểm check-in","recommendationReason":"Nhiều góc chụp ảnh, check-in đẹp","matchingKeywords":["chụp ảnh","check-in","góc ảnh"]}'),
    ('MEMORY_STORIES', '{"semanticPhrase":"câu chuyện lịch sử, kiến thức, truyền thuyết","recommendationReason":"Gắn với câu chuyện, truyền thuyết thú vị","matchingKeywords":["truyền thuyết","câu chuyện","lịch sử"]}'),
    ('MEMORY_UNFORGETTABLE', '{"semanticPhrase":"trải nghiệm độc đáo, khó quên","recommendationReason":"Trải nghiệm độc đáo, khó quên","matchingKeywords":["độc đáo","hiếm có","nổi tiếng","đặc biệt"]}'),
    ('MEMORY_TOGETHER', '{"semanticPhrase":"kỷ niệm cùng mọi người, hoạt động chung","recommendationReason":"Dễ tạo kỷ niệm cùng mọi người","matchingKeywords":["gia đình","nhóm bạn","cùng nhau"]}')
) AS seed(code, config)
WHERE o.code = seed.code AND o.recommendation_config IS NULL;

-- Older Admin-created codes remain unchanged. Existing labels provide a semantic phrase when
-- there was no previous rule. Dining requires an explicit keyword or category before selection.
UPDATE form_options
SET recommendation_config = CASE WHEN group_code = 'PACE'
    THEN jsonb_build_object('semanticPhrase', label, 'placesPerDay', 4)
    ELSE jsonb_build_object('semanticPhrase', label)
    END
WHERE recommendation_config IS NULL
  AND group_code IN ('PACE', 'TRANSPORT', 'COMPANION');

UPDATE preference_question_options
SET recommendation_config = jsonb_build_object('semanticPhrase', label)
WHERE recommendation_config IS NULL;

-- Mirror existing special need references, including custom codes. Foreign keys from saved
-- profiles still refer to the existing special_needs rows.
INSERT INTO form_options (group_code, option_code, label, sort_order, active)
SELECT 'SPECIAL_NEED', code, name, 100, code NOT IN ('other', 'diet', 'allergy')
FROM special_needs
ON CONFLICT DO NOTHING;
