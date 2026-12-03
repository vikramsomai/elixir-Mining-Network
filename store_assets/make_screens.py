import os
from PIL import Image, ImageDraw, ImageFont, ImageFilter

brain_dir = r"C:\Users\vikram somai\.gemini\antigravity\brain\282031c9-3812-4988-b3af-b5cdc4431da1"
store_dir = r"C:\Users\vikram somai\AndroidStudioProjects\Patra\store_assets\screenshots"
os.makedirs(store_dir, exist_ok=True)

configs = [
    {
        "file": "deep_audit_live.png",
        "out": "screenshot_1_home.png",
        "tag": "DECENTRALIZED MINING",
        "head1": "Decentralized ",
        "head2": "Cloud Mining",
        "sub": "Mine LYX tokens 24/7 with zero battery drain.",
        "color": (255, 91, 34)
    },
    {
        "file": "screen_tab_mining_real.png",
        "out": "screenshot_2_mining.png",
        "tag": "24-HOUR RIGS",
        "head1": "One-Tap ",
        "head2": "Rig Activation",
        "sub": "Automated offline accrual with multi-tier upgrades.",
        "color": (0, 206, 201)
    },
    {
        "file": "audit_spin_activity.png",
        "out": "screenshot_3_spin.png",
        "tag": "DAILY REWARDS",
        "head1": "Daily Lucky ",
        "head2": "Spins & Games",
        "sub": "Spin the daily prize wheel for bonus LYX & tickets.",
        "color": (243, 156, 18)
    },
    {
        "file": "audit_rewards_real_cards.png",
        "out": "screenshot_4_rewards.png",
        "tag": "INSTANT REDEMPTION",
        "head1": "Redeem Top ",
        "head2": "Gift Cards",
        "sub": "Amazon, Google Play, Steam, PayPal & global codes.",
        "color": (0, 184, 148)
    },
    {
        "file": "device_screen_leaderboard.png",
        "out": "screenshot_5_leaderboard.png",
        "tag": "MONTHLY POOLS",
        "head1": "$500+ Monthly ",
        "head2": "Prize Pool",
        "sub": "Climb the leaderboard and enter community raffles.",
        "color": (162, 155, 254)
    },
    {
        "file": "verify_squad_fixed.png",
        "out": "screenshot_6_squad.png",
        "tag": "SQUAD MULTIPLIER",
        "head1": "Build Your ",
        "head2": "Mining Squad",
        "sub": "Earn +5% boost per active friend (up to +50%).",
        "color": (255, 118, 117)
    },
    {
        "file": "screen_streak_week_live2.png",
        "out": "screenshot_7_streak.png",
        "tag": "COMPOUND BOOST",
        "head1": "Daily Streaks ",
        "head2": "& Fast-Wins",
        "sub": "Maintain your streak for compounding multipliers.",
        "color": (253, 203, 110)
    }
]

W, H = 1080, 1920

try:
    font_tag = ImageFont.truetype("arialbd.ttf", 22)
    font_head = ImageFont.truetype("arialbd.ttf", 52)
    font_sub = ImageFont.truetype("arial.ttf", 28)
except:
    font_tag = ImageFont.load_default()
    font_head = ImageFont.load_default()
    font_sub = ImageFont.load_default()

for i, cfg in enumerate(configs):
    canvas = Image.new("RGBA", (W, H), (12, 14, 22, 255))
    draw = ImageDraw.Draw(canvas)

    for y in range(H):
        factor = y / float(H)
        r = int(12 + factor * 8)
        g = int(14 + factor * 10)
        b = int(22 + factor * 18)
        draw.line([(0, y), (W, y)], fill=(r, g, b))

    col = cfg["color"]

    glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d_glow = ImageDraw.Draw(glow)
    for r in range(400, 0, -10):
        alpha = int(45 * (1.0 - (r / 400.0)))
        d_glow.ellipse([W//2 - r, 320 - r, W//2 + r, 320 + r], fill=(col[0], col[1], col[2], alpha))
    glow = glow.filter(ImageFilter.GaussianBlur(35))
    canvas.paste(glow, (0, 0), glow)

    # 1. Category Tag Pill
    tag_text = cfg["tag"]
    tw = len(tag_text) * 14 + 36
    pill_x = (W - tw) // 2
    pill_y = 65
    draw.rounded_rectangle([pill_x, pill_y, pill_x + tw, pill_y + 40], radius=20, fill=(24, 27, 42, 230), outline=(col[0], col[1], col[2], 180), width=2)
    draw.ellipse([pill_x + 14, pill_y + 15, pill_x + 24, pill_y + 25], fill=col)
    draw.text((pill_x + 32, pill_y + 8), tag_text, font=font_tag, fill=(240, 245, 255))

    # 2. Main Headline
    head1 = cfg["head1"]
    head2 = cfg["head2"]
    full_head = head1 + head2
    bbox_full = draw.textbbox((0, 0), full_head, font=font_head)
    hw = bbox_full[2] - bbox_full[0]
    hx = (W - hw) // 2
    hy = 135
    draw.text((hx, hy), head1, font=font_head, fill=(255, 255, 255))
    bbox_h1 = draw.textbbox((0, 0), head1, font=font_head)
    h1_w = bbox_h1[2] - bbox_h1[0]
    draw.text((hx + h1_w, hy), head2, font=font_head, fill=col)

    # 3. Subtitle
    sub = cfg["sub"]
    bbox_sub = draw.textbbox((0, 0), sub, font=font_sub)
    sw = bbox_sub[2] - bbox_sub[0]
    sx = (W - sw) // 2
    draw.text((sx, 215), sub, font=font_sub, fill=(160, 175, 205))

    # 4. Device Mockup Frame
    src_path = os.path.join(brain_dir, cfg["file"])
    src_img = Image.open(src_path).convert("RGBA")

    frame_w = 840
    frame_h = 1620
    fx = (W - frame_w) // 2
    fy = 310

    phone_shadow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d_psh = ImageDraw.Draw(phone_shadow)
    d_psh.rounded_rectangle([fx - 15, fy - 10, fx + frame_w + 15, fy + frame_h + 10], radius=55, fill=(0, 0, 0, 180))
    phone_shadow = phone_shadow.filter(ImageFilter.GaussianBlur(25))
    canvas.paste(phone_shadow, (0, 0), phone_shadow)

    bezel = Image.new("RGBA", (frame_w, frame_h), (25, 28, 40, 255))
    d_bez = ImageDraw.Draw(bezel)
    d_bez.rounded_rectangle([0, 0, frame_w, frame_h], radius=50, fill=(20, 23, 34, 255), outline=(55, 62, 85, 255), width=4)

    screen_w = frame_w - 24
    screen_h = frame_h - 24
    scaled_screen = src_img.resize((screen_w, screen_h), Image.Resampling.LANCZOS)

    screen_mask = Image.new("L", (screen_w, screen_h), 0)
    d_smask = ImageDraw.Draw(screen_mask)
    d_smask.rounded_rectangle([0, 0, screen_w, screen_h], radius=40, fill=255)

    bezel.paste(scaled_screen, (12, 12), screen_mask)

    bezel_mask = Image.new("L", (frame_w, frame_h), 0)
    d_bmask = ImageDraw.Draw(bezel_mask)
    d_bmask.rounded_rectangle([0, 0, frame_w, frame_h], radius=50, fill=255)

    canvas.paste(bezel, (fx, fy), bezel_mask)

    out_path = os.path.join(store_dir, cfg["out"])
    canvas.save(out_path, "PNG", optimize=True)
    brain_out = os.path.join(brain_dir, cfg["out"])
    canvas.save(brain_out, "PNG", optimize=True)
    size_kb = os.path.getsize(out_path) // 1024
    print(f"[{i+1}/7] Saved {cfg['out']} ({size_kb} KB)")

print("All 7 screenshots created successfully!")
