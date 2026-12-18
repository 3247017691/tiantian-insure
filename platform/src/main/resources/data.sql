INSERT INTO product SELECT 'harbor','晴湾住院医疗险','HEALTH',0.0012,true WHERE NOT EXISTS (SELECT 1 FROM product WHERE id='harbor');
INSERT INTO product SELECT 'grove','青林定期寿险','LIFE',0.0008,true WHERE NOT EXISTS (SELECT 1 FROM product WHERE id='grove');
INSERT INTO product SELECT 'tide','潮汐五年储蓄险','SAVING',0.018,true WHERE NOT EXISTS (SELECT 1 FROM product WHERE id='tide');
