-- Read-only. Which brands / products the new rules would block.
BEGIN READ ONLY;
WITH eff AS (
  SELECT p.id, p.status, p.name, b.id AS brand_id, b.brand_name,
    upper(trim(coalesce(nullif(trim(b.address_country),''), b.country, ''))) IN
      ('AT','BE','BG','HR','CY','CZ','DK','EE','FI','FR','DE','GR','HU','IE','IT','LV','LT','LU','MT','NL','PL','PT','RO','SK','SI','ES','SE') AS eu,
    coalesce(nullif(trim(p.manufacturer_name),''),    nullif(trim(b.manufacturer_name),''))    AS mn,
    coalesce(nullif(trim(p.manufacturer_address),''), nullif(trim(b.manufacturer_address),'')) AS ma,
    coalesce(nullif(trim(p.manufacturer_email),''),   nullif(trim(b.manufacturer_email),''))   AS me,
    coalesce(nullif(trim(p.eu_responsible_name),''),    nullif(trim(b.eu_responsible_name),''))    AS en,
    coalesce(nullif(trim(p.eu_responsible_address),''), nullif(trim(b.eu_responsible_address),'')) AS ea,
    coalesce(nullif(trim(p.eu_responsible_email),''),   nullif(trim(b.eu_responsible_email),''))   AS ee
  FROM products p JOIN brand_partners b ON b.id = p.brand_id
)
SELECT 'gpsr' AS rule, brand_name, status, count(*) AS products
FROM eff WHERE mn IS NULL OR ma IS NULL OR me IS NULL OR (NOT eu AND (en IS NULL OR ea IS NULL OR ee IS NULL))
GROUP BY brand_name, status ORDER BY brand_name, status;

SELECT 'brand without manufacturer defaults' AS rule, brand_name, status,
       coalesce(nullif(trim(address_country),''), country) AS country
FROM brand_partners
WHERE coalesce(trim(manufacturer_name),'')='' OR coalesce(trim(manufacturer_address),'')='' OR coalesce(trim(manufacturer_email),'')=''
ORDER BY brand_name;

SELECT 'required fields' AS rule, b.brand_name, p.id AS product_id, p.status,
  concat_ws(',', CASE WHEN coalesce(trim(p.description),'')='' THEN 'description' END,
                 CASE WHEN coalesce(trim(p.material),'')='' THEN 'material' END,
                 CASE WHEN coalesce(trim(p.origin_country),'')='' THEN 'originCountry' END,
                 CASE WHEN coalesce(trim(p.care_instructions),'')='' THEN 'careInstructions' END) AS blank
FROM products p JOIN brand_partners b ON b.id = p.brand_id
WHERE coalesce(trim(p.description),'')='' OR coalesce(trim(p.material),'')='' OR coalesce(trim(p.origin_country),'')='' OR coalesce(trim(p.care_instructions),'')=''
ORDER BY b.brand_name, p.id;

SELECT 'sale price' AS rule, b.brand_name, l.product_id, l.id AS listing_id, l.price, l.discount_price, l.active
FROM listings l JOIN products p ON p.id = l.product_id JOIN brand_partners b ON b.id = p.brand_id
WHERE l.discount_price > 0 AND l.discount_price >= l.price
ORDER BY b.brand_name, l.id;
ROLLBACK;
