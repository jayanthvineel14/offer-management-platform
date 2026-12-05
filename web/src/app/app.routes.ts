import { Routes } from '@angular/router';

import { OfferBuilder } from './offers/offer-builder/offer-builder';
import { OfferDetail } from './offers/offer-detail/offer-detail';
import { OfferList } from './offers/offer-list';

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'offers' },
  { path: 'offers', component: OfferList, title: 'Offers' },
  { path: 'offers/new', component: OfferBuilder, title: 'New offer' },
  { path: 'offers/:id', component: OfferDetail, title: 'Offer' },
  { path: 'offers/:id/edit', component: OfferBuilder, title: 'Edit offer' },
  { path: '**', redirectTo: 'offers' },
];
